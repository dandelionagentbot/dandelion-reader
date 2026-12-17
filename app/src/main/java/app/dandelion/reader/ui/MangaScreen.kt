package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.R
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.RemoteMangaSource
import app.dandelion.reader.network.SourceFetchType
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun AppModePill(
    active: AppMode,
    onSelect: (AppMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Ink.Surface)
            .border(.5.dp, Ink.Line.copy(alpha = .7f), RoundedCornerShape(10.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppMode.entries.forEach { mode ->
            val isSelected = mode == active
            Surface(
                onClick = { if (!isSelected) onSelect(mode) },
                color = if (isSelected) Ink.Accent.copy(alpha = .18f) else Ink.Surface,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.semantics { selected = isSelected },
            ) {
                Text(
                    mode.label,
                    color = if (isSelected) Ink.Accent else Ink.Muted,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MangaMainScreen(
    vm: MangaViewModel,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    onDisplayFilter: () -> Unit,
    onManageShelves: () -> Unit,
) {
    val ui by vm.libraryUi.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val updates by vm.updates.collectAsStateWithLifecycle()
    val updatesRefreshing by vm.updatesRefreshing.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val downloadProgress by vm.downloadProgress.collectAsStateWithLifecycle()
    val sourceBrowse by vm.sourceBrowse.collectAsStateWithLifecycle()
    val activeDetailId by vm.activeDetailSeriesId.collectAsStateWithLifecycle()

    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val topProtection = Ink.Background.copy(alpha = .96f)
    val destinations = MangaDestination.entries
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

    val activeTab = destinations[programmaticTarget ?: pagerState.currentPage]

    Box(Modifier.fillMaxSize().background(Ink.Background)) {
        Scaffold(
            containerColor = Ink.Background,
            bottomBar = {
                MangaBottomTabs(
                    selected = activeTab,
                    activeDownloads = downloads.count { it.chapter.isDownloadActive },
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
                    when (destinations[page]) {
                        MangaDestination.LIBRARY -> MangaLibraryTab(
                            vm = vm,
                            ui = ui,
                            sync = sync,
                            incognito = prefs.mangaIncognito,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                            onDisplayFilter = onDisplayFilter,
                            onManageShelves = onManageShelves,
                        )
                        MangaDestination.UPDATES -> MangaUpdatesTab(
                            vm = vm,
                            updates = updates,
                            refreshing = updatesRefreshing,
                            incognito = prefs.mangaIncognito,
                            downloadProgress = downloadProgress,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                        )
                        MangaDestination.BROWSE -> MangaBrowseTab(
                            vm = vm,
                            pinnedSourceIds = prefs.mangaPinnedSources,
                            incognito = prefs.mangaIncognito,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                        )
                        MangaDestination.DOWNLOADS -> MangaDownloadsTab(
                            vm = vm,
                            downloads = downloads,
                            downloadProgress = downloadProgress,
                            incognito = prefs.mangaIncognito,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                        )
                    }
                }
                Spacer(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .windowInsetsTopHeight(WindowInsets.statusBars)
                        .background(topProtection),
                )
            }
        }

        // Source Browse screen overlay
        sourceBrowse?.let { browse ->
            SourceBrowseScreen(
                state = browse,
                vm = vm,
                onBack = vm::closeSource,
                onSelectManga = vm::openRemoteSeriesDetail,
            )
        }

        // Series Detail screen overlay
        if (activeDetailId != null) {
            MangaSeriesDetailScreen(
                vm = vm,
                allCategories = ui.allCategories,
                onBack = vm::closeSeriesDetail,
            )
        }
    }
}

@Composable
private fun MangaTabHeader(
    title: String,
    incognito: Boolean,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    trailingAction: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DANDELION READER",
                color = Ink.Muted,
                fontSize = 10.sp,
                letterSpacing = 1.8.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            AppModePill(active = AppMode.MANGA, onSelect = onSwitchMode)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Ink.Text, style = MaterialTheme.typography.headlineLarge)
                if (incognito) {
                    Surface(
                        color = Ink.Warm.copy(alpha = .16f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Symbols.Incognito, "Incognito active", Modifier.size(13.dp), tint = Ink.Warm)
                            Spacer(Modifier.width(4.dp))
                            Text("Incognito", color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (trailingAction != null) trailingAction()
            IconButton(onSettings) {
                Icon(Symbols.Settings, "Manga settings", tint = Ink.Text, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun MangaLibraryTab(
    vm: MangaViewModel,
    ui: MangaLibraryUi,
    sync: MangaSyncStatus,
    incognito: Boolean,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    onDisplayFilter: () -> Unit,
    onManageShelves: () -> Unit,
) {
    val context = LocalContext.current
    val pullState = rememberPullToRefreshState()
    val gridColumns = ui.gridColumns
    val isCompactList = gridColumns == 0
    val gridState = rememberSaveable(ui.selectedCategoryId ?: -1, saver = LazyGridState.Saver) { LazyGridState() }
    val listState = rememberSaveable(ui.selectedCategoryId ?: -1, saver = LazyListState.Saver) { LazyListState() }

    PullToRefreshBox(
        isRefreshing = sync.active,
        onRefresh = vm.repository::refreshLibrary,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = sync.active,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding()),
                containerColor = Ink.Raised,
                color = Ink.Accent,
            )
        },
    ) {
        val headerContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                MangaTabHeader(
                    title = "Manga",
                    incognito = incognito,
                    onSwitchMode = onSwitchMode,
                    onSettings = onSettings,
                    trailingAction = {
                        IconButton(vm.repository::refreshLibrary, enabled = !sync.active) {
                            if (sync.active) CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                            else Icon(Symbols.Refresh, "Sync Suwayomi library", tint = Ink.Muted, modifier = Modifier.size(22.dp))
                        }
                    },
                )

                // Scrollable shelf pills (All + Suwayomi categories like Manga / Manhwa / Manhua)
                if (ui.visibleCategories.isNotEmpty() || ui.allCategories.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (ui.showAllShelf) {
                            item(key = "shelf-all") {
                                ShelfPill(
                                    label = "All",
                                    count = ui.allLibraryCount,
                                    selected = ui.selectedCategoryId == null,
                                    onClick = { vm.selectCategory(null) },
                                )
                            }
                        }
                        items(ui.visibleCategories, key = { "shelf-${it.id}" }) { cat ->
                            ShelfPill(
                                label = cat.name,
                                count = ui.countByCategory[cat.id] ?: 0,
                                selected = ui.selectedCategoryId == cat.id,
                                onClick = { vm.selectCategory(cat.id) },
                            )
                        }
                        item(key = "shelf-manage") {
                            IconButton(onManageShelves, modifier = Modifier.size(34.dp)) {
                                Icon(Symbols.Shelf, "Manage shelves", tint = Ink.Muted, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }

                SearchField(
                    value = ui.filter.query,
                    change = vm::search,
                    placeholder = "Search title, author, genre…",
                    onFilters = onDisplayFilter,
                    filterActive = ui.filter.hasActiveFilters,
                )

                // Active filters / Offline / Pending sync / Error status row
                if (ui.filter.hasActiveFilters || !ui.online || ui.pendingSyncCount > 0 || sync.error != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ui.filter.hasActiveFilters) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (ui.filter.unreadOnly) {
                                    InputChip(selected = true, onClick = { vm.setUnreadOnly(false) }, label = { Text("Unread") }, trailingIcon = { Icon(Symbols.Close, null, Modifier.size(14.dp)) })
                                }
                                if (ui.filter.downloadedOnly) {
                                    InputChip(selected = true, onClick = { vm.setDownloadedOnly(false) }, label = { Text("Downloaded") }, trailingIcon = { Icon(Symbols.Close, null, Modifier.size(14.dp)) })
                                }
                                if (ui.filter.bookmarkedOnly) {
                                    InputChip(selected = true, onClick = { vm.setBookmarkedOnly(false) }, label = { Text("Bookmarked") }, trailingIcon = { Icon(Symbols.Close, null, Modifier.size(14.dp)) })
                                }
                                if (ui.filter.status != MangaStatusFilter.ALL) {
                                    InputChip(selected = true, onClick = { vm.setStatusFilter(MangaStatusFilter.ALL) }, label = { Text(ui.filter.status.label) }, trailingIcon = { Icon(Symbols.Close, null, Modifier.size(14.dp)) })
                                }
                                if (ui.filter.sourceName.isNotBlank()) {
                                    InputChip(selected = true, onClick = { vm.setSourceFilter("") }, label = { Text(ui.filter.sourceName) }, trailingIcon = { Icon(Symbols.Close, null, Modifier.size(14.dp)) })
                                }
                            }
                        }
                        if (!ui.online) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Symbols.CloudOff, null, Modifier.size(15.dp), tint = Ink.Muted)
                                Spacer(Modifier.width(8.dp))
                                val text = if (ui.pendingSyncCount > 0) "Offline · ${ui.pendingSyncCount} updates queued" else "Offline · cached library"
                                Text(text, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        } else if (ui.pendingSyncCount > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Symbols.Refresh, null, Modifier.size(14.dp), tint = Ink.Warm)
                                Spacer(Modifier.width(8.dp))
                                Text("${ui.pendingSyncCount} offline progress updates waiting to sync", color = Ink.Warm, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (sync.error != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sync.error.orEmpty(), Modifier.weight(1f), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                TextButton(if (sync.needsAuthentication) { { vm.editConnection(true) } } else vm.repository::refreshLibrary) {
                                    Text(if (sync.needsAuthentication) "Sign in" else "Retry")
                                }
                            }
                        }
                    }
                }

                // Compact "Continue reading" strip at top of active shelf
                val continueItem = ui.continueReading
                if (continueItem != null && ui.filter.query.isBlank() && !ui.filter.hasActiveFilters) {
                    MangaContinueReadingStrip(
                        series = continueItem,
                        context = context,
                        onResume = { vm.resumeSeries(continueItem.id) },
                        onDetails = { vm.openSeriesDetail(continueItem.id) },
                    )
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val shelfName = ui.visibleCategories.firstOrNull { it.id == ui.selectedCategoryId }?.name ?: "All series"
                    Text(
                        if (ui.filter.query.isNotBlank()) "Search results" else shelfName,
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.Text,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${ui.series.size} · ${ui.filter.sort.label}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (isCompactList) {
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
                if (ui.series.isEmpty()) {
                    item(key = "empty", contentType = "empty") { MangaLibraryEmptyState(ui, sync.active, vm) }
                }
                items(ui.series, key = { it.series.id }, contentType = { "series-row" }) { entry ->
                    MangaSeriesListRow(
                        series = entry.series,
                        context = context,
                        onClick = { vm.openSeriesDetail(entry.series.id) },
                        onResume = { vm.resumeSeries(entry.series.id) },
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                state = gridState,
                modifier = Modifier.fillMaxSize().imePadding(),
                contentPadding = PaddingValues(
                    start = 18.dp,
                    end = 18.dp,
                    top = insets.calculateTopPadding() + 14.dp,
                    bottom = insets.calculateBottomPadding() + 24.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { headerContent() }
                if (ui.series.isEmpty()) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                        MangaLibraryEmptyState(ui, sync.active, vm)
                    }
                }
                items(ui.series, key = { it.series.id }, contentType = { "series-tile" }) { entry ->
                    MangaSeriesGridTile(
                        series = entry.series,
                        context = context,
                        dense = gridColumns >= 4,
                        onClick = { vm.openSeriesDetail(entry.series.id) },
                        onLongClick = { vm.resumeSeries(entry.series.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Ink.Accent.copy(alpha = .18f) else Ink.Surface,
        border = BorderStroke(.5.dp, if (selected) Ink.Accent.copy(alpha = .5f) else Ink.Line.copy(alpha = .6f)),
        modifier = Modifier.semantics { this.selected = selected },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                label,
                color = if (selected) Ink.Accent else Ink.Text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
            Text(
                count.toString(),
                color = if (selected) Ink.Accent.copy(alpha = .85f) else Ink.Muted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MangaContinueReadingStrip(
    series: MangaSeriesEntity,
    context: android.content.Context,
    onResume: () -> Unit,
    onDetails: () -> Unit,
) {
    Surface(
        color = Ink.Surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .55f)),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onResume, onLongClick = onDetails, onLongClickLabel = "Series details"),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(46.dp).height(66.dp))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text("CONTINUE READING", color = Ink.Accent, fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(series.title, color = Ink.Text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = buildList {
                    if (series.unreadCount > 0) add("${series.unreadCount} unread") else add("Caught up")
                    if (series.downloadedCount > 0) add("${series.downloadedCount} offline")
                }.joinToString(" · ")
                Text(sub, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Symbols.Forward, "Resume reading", Modifier.size(20.dp), tint = Ink.Accent)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MangaSeriesGridTile(
    series: MangaSeriesEntity,
    context: android.content.Context,
    dense: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        Modifier
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Resume series")
            .semantics(mergeDescendants = true) {
                contentDescription = "${series.title}, ${series.unreadCount} unread chapters"
            },
    ) {
        Box {
            MangaCover(series.id, series.title, series.coverPath, context, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
            // Top-left unread & downloaded count badges
            if (series.unreadCount > 0 || series.downloadedCount > 0) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(5.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (series.unreadCount > 0) {
                        Surface(
                            color = Ink.Background.copy(alpha = .90f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(.5.dp, Ink.Accent.copy(alpha = .45f)),
                        ) {
                            Text(
                                series.unreadCount.toString(),
                                color = Ink.Accent,
                                fontSize = if (dense) 9.sp else 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                    if (series.downloadedCount > 0) {
                        Surface(
                            color = Ink.Background.copy(alpha = .90f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(.5.dp, Ink.Warm.copy(alpha = .45f)),
                        ) {
                            Text(
                                series.downloadedCount.toString(),
                                color = Ink.Warm,
                                fontSize = if (dense) 9.sp else 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            series.title,
            color = Ink.Text,
            fontSize = if (dense) 11.sp else 12.5.sp,
            lineHeight = if (dense) 14.sp else 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MangaSeriesListRow(
    series: MangaSeriesEntity,
    context: android.content.Context,
    onClick: () -> Unit,
    onResume: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Surface.copy(alpha = .65f))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(44.dp).height(64.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(series.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                if (series.author.isNotBlank()) add(series.author)
                if (series.sourceName.isNotBlank()) add(series.sourceName)
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (series.unreadCount > 0) {
                    Text("${series.unreadCount} unread", color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                }
                if (series.downloadedCount > 0) {
                    Text("${series.downloadedCount} offline", color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        IconButton(onResume) {
            Icon(Symbols.Forward, "Resume series", Modifier.size(18.dp), tint = Ink.Accent)
        }
    }
}

@Composable
private fun MangaLibraryEmptyState(ui: MangaLibraryUi, syncing: Boolean, vm: MangaViewModel) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                ui.filter.query.isNotBlank() || ui.filter.hasActiveFilters -> "No matching series"
                syncing -> "Syncing your shelves…"
                else -> "This shelf is quiet"
            },
            style = MaterialTheme.typography.headlineMedium,
            color = Ink.Text,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            when {
                ui.filter.query.isNotBlank() || ui.filter.hasActiveFilters -> "Try clearing a filter or searching another title."
                syncing -> "Fetching categories and series from Suwayomi."
                else -> "Browse sources to add series, or pull down to refresh."
            },
            color = Ink.Muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (ui.filter.hasActiveFilters) {
            Spacer(Modifier.height(14.dp))
            TextButton(vm::clearFilters) { Text("Clear filters") }
        }
    }
}

@Composable
fun MangaCover(
    id: String,
    title: String,
    coverPath: String?,
    context: android.content.Context,
    modifier: Modifier = Modifier,
) {
    var loaded by remember(id, coverPath) { mutableStateOf(false) }
    val request = remember(id, coverPath, context) {
        ImageRequest.Builder(context)
            .data(coverPath?.let(::File))
            .memoryCacheKey("manga:$id:$coverPath")
            .crossfade(if (ValueAnimator.areAnimatorsEnabled()) 140 else 0)
            .build()
    }
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Ink.Raised)
            .border(.5.dp, Ink.Line.copy(alpha = .55f), RoundedCornerShape(6.dp)),
    ) {
        if (!loaded) {
            Column(
                Modifier.fillMaxSize().padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(34.dp))
                if (coverPath == null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        title,
                        color = Ink.Text.copy(alpha = .75f),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Serif,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { loaded = true },
            onError = { loaded = false },
            onLoading = { loaded = false },
        )
    }
}

@Composable
private fun BrowseRemoteCover(
    remote: RemoteMangaSeries,
    vm: MangaViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var cachedFile by remember(remote.remoteId, remote.thumbnailUrl) { mutableStateOf<File?>(null) }
    LaunchedEffect(remote.remoteId, remote.thumbnailUrl) {
        cachedFile = vm.repository.loadBrowseThumbnail(remote.remoteId, remote.thumbnailUrl)
    }
    MangaCover(
        id = "remote:${remote.remoteId}",
        title = remote.title,
        coverPath = cachedFile?.path,
        context = context,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaUpdatesTab(
    vm: MangaViewModel,
    updates: List<MangaChapterWithSeries>,
    refreshing: Boolean,
    incognito: Boolean,
    downloadProgress: Map<String, MangaDownloadProgress>,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val pullState = rememberPullToRefreshState()
    val grouped = remember(updates) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val formatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
        updates.groupBy { entry ->
            val ts = entry.chapter.fetchedAt.takeIf { it > 0L } ?: entry.chapter.uploadDate
            if (ts <= 0L) "Earlier"
            else {
                val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
                when (date) {
                    today -> "Today"
                    today.minusDays(1) -> "Yesterday"
                    else -> date.format(formatter)
                }
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { vm.refreshUpdates(triggerServerUpdate = false) },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding()),
                containerColor = Ink.Raised,
                color = Ink.Accent,
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = insets.calculateTopPadding() + 14.dp,
                bottom = insets.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header", contentType = "header") {
                MangaTabHeader(
                    title = "Updates",
                    incognito = incognito,
                    onSwitchMode = onSwitchMode,
                    onSettings = onSettings,
                    trailingAction = {
                        IconButton(onClick = { vm.refreshUpdates(triggerServerUpdate = true) }, enabled = !refreshing) {
                            if (refreshing) CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                            else Icon(Symbols.Refresh, "Check server for new chapters", tint = Ink.Accent, modifier = Modifier.size(22.dp))
                        }
                    },
                )
            }
            if (updates.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No recent updates", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(10.dp))
                        Text("Tap refresh to check Suwayomi for newly fetched chapters.", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(onClick = { vm.refreshUpdates(triggerServerUpdate = true) }, shape = RoundedCornerShape(14.dp)) {
                            Text("Check for updates")
                        }
                    }
                }
            } else {
                grouped.forEach { (dateLabel, entries) ->
                    item(key = "date:$dateLabel", contentType = "date") {
                        Text(
                            dateLabel,
                            color = Ink.Accent,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                        )
                    }
                    items(entries, key = { "upd:${it.chapter.id}" }, contentType = { "update" }) { item ->
                        val series = item.series ?: return@items
                        val ch = item.chapter
                        val prog = downloadProgress[ch.id]
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Ink.Surface.copy(alpha = .7f))
                                .clickable { vm.openChapterInReader(series.id, ch.id) }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MangaCover(
                                series.id,
                                series.title,
                                series.coverPath,
                                context,
                                Modifier.width(42.dp).height(60.dp).clickable { vm.openSeriesDetail(series.id) },
                            )
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(
                                    series.title,
                                    color = if (ch.isRead) Ink.Muted else Ink.Text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    ch.name,
                                    color = if (ch.isRead) Ink.Muted.copy(alpha = .75f) else Ink.Text.copy(alpha = .85f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (ch.scanlator.isNotBlank()) {
                                    Text(ch.scanlator, color = Ink.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            ChapterDownloadButton(
                                chapter = ch,
                                progress = prog,
                                onDownload = { vm.downloadChapter(ch.id) },
                                onCancel = { vm.cancelChapterDownload(ch.id) },
                                onDelete = { vm.deleteChapterDownload(ch.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MangaBrowseTab(
    vm: MangaViewModel,
    pinnedSourceIds: Set<String>,
    incognito: Boolean,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val loading by vm.sourcesLoading.collectAsStateWithLifecycle()
    val error by vm.sourcesError.collectAsStateWithLifecycle()
    val globalActive by vm.globalSearchActive.collectAsStateWithLifecycle()
    val globalResults by vm.globalSearchResults.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current

    var searchInput by rememberSaveable { mutableStateOf("") }
    var selectedLang by rememberSaveable { mutableStateOf("all") }

    LaunchedEffect(Unit) {
        if (sources.isEmpty() && !loading) vm.loadSources()
    }

    val languages = remember(sources) {
        listOf("all") + sources.map { it.lang.lowercase() }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val filteredSources = remember(sources, searchInput, selectedLang, globalActive) {
        val needle = normalizeSearch(searchInput)
        sources.filter { src ->
            val langMatch = selectedLang == "all" || src.lang.equals(selectedLang, ignoreCase = true)
            val textMatch = globalActive || needle.isBlank() ||
                normalizeSearch(src.displayName).contains(needle) ||
                normalizeSearch(src.lang).contains(needle)
            langMatch && textMatch
        }
    }
    val pinnedSources = remember(filteredSources, pinnedSourceIds) { filteredSources.filter { it.id in pinnedSourceIds } }
    val otherSources = remember(filteredSources, pinnedSourceIds) { filteredSources.filter { it.id !in pinnedSourceIds } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = insets.calculateTopPadding() + 14.dp,
            bottom = insets.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", contentType = "header") {
            MangaTabHeader(
                title = "Browse",
                incognito = incognito,
                onSwitchMode = onSwitchMode,
                onSettings = onSettings,
                trailingAction = {
                    IconButton(vm::loadSources, enabled = !loading) {
                        if (loading) CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                        else Icon(Symbols.Refresh, "Refresh sources", tint = Ink.Muted, modifier = Modifier.size(22.dp))
                    }
                },
            )
        }

        item(key = "search", contentType = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(Ink.Surface)
                        .padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Symbols.Search, null, Modifier.size(20.dp), tint = Ink.Muted)
                    Spacer(Modifier.width(10.dp))
                    BasicTextField(
                        value = searchInput,
                        onValueChange = {
                            searchInput = it
                            if (it.isBlank() && globalActive) vm.clearGlobalSearch()
                        },
                        modifier = Modifier.weight(1f).padding(vertical = 15.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
                        cursorBrush = SolidColor(Ink.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            focusManager.clearFocus()
                            if (searchInput.isNotBlank()) vm.runGlobalSearch(searchInput)
                        }),
                        decorationBox = { field ->
                            if (searchInput.isEmpty()) Text("Filter sources or global search…", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                            field()
                        },
                    )
                    if (searchInput.isNotEmpty()) {
                        IconButton({
                            searchInput = ""
                            vm.clearGlobalSearch()
                        }) { Icon(Symbols.Cancel, "Clear", Modifier.size(18.dp), tint = Ink.Muted) }
                    }
                }

                if (searchInput.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { focusManager.clearFocus(); vm.runGlobalSearch(searchInput) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.Background),
                        ) {
                            Icon(Symbols.Search, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Global search \"$searchInput\"", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (globalActive) {
                            TextButton(vm::clearGlobalSearch) { Text("Show sources") }
                        }
                    }
                }
            }
        }

        if (globalActive) {
            items(globalResults, key = { "gs:${it.source.id}" }, contentType = { "global-result" }) { result ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Ink.Surface.copy(alpha = .7f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(result.source.displayName, color = Ink.Text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(result.source.lang.uppercase(), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    when {
                        result.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Ink.Accent, trackColor = Ink.Line)
                        result.error != null -> Text(result.error, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        result.items.isEmpty() -> Text("No results", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(result.items.take(15), key = { "${result.source.id}:${it.remoteId}" }) { manga ->
                                Column(
                                    Modifier.width(96.dp).clickable { vm.openRemoteSeriesDetail(manga) },
                                ) {
                                    Box {
                                        BrowseRemoteCover(manga, vm, Modifier.width(96.dp).height(140.dp))
                                        if (manga.inLibrary) {
                                            Surface(
                                                color = Ink.Background.copy(alpha = .9f),
                                                shape = RoundedCornerShape(6.dp),
                                                modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
                                            ) {
                                                Text("In library", color = Ink.Accent, fontSize = 9.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(5.dp))
                                    Text(manga.title, color = Ink.Text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (languages.size > 2) {
                item(key = "langs", contentType = "langs") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(languages, key = { "lang:$it" }) { lang ->
                            FilterChip(
                                selected = selectedLang == lang,
                                onClick = { selectedLang = lang },
                                label = { Text(if (lang == "all") "All languages" else lang.uppercase()) },
                            )
                        }
                    }
                }
            }

            if (error != null) {
                item(key = "err", contentType = "err") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(error.orEmpty(), Modifier.weight(1f), color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                        TextButton(vm::loadSources) { Text("Retry") }
                    }
                }
            }

            if (pinnedSources.isNotEmpty()) {
                item(key = "pinned-header", contentType = "section") {
                    Text("Pinned sources", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                }
                items(pinnedSources, key = { "pin:${it.id}" }, contentType = { "source" }) { src ->
                    SourceRow(src, pinned = true, onOpen = { vm.openSource(src) }, onPin = { vm.togglePinSource(src.id) })
                }
            }

            if (otherSources.isNotEmpty()) {
                item(key = "all-header", contentType = "section") {
                    Text(if (pinnedSources.isNotEmpty()) "All sources" else "Installed sources", color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
                }
                items(otherSources, key = { "src:${it.id}" }, contentType = { "source" }) { src ->
                    SourceRow(src, pinned = false, onOpen = { vm.openSource(src) }, onPin = { vm.togglePinSource(src.id) })
                }
            }

            if (!loading && sources.isEmpty() && error == null) {
                item(key = "empty-src", contentType = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No sources installed", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(10.dp))
                        Text("Install extensions on your Suwayomi-Server to browse manga.", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRow(
    source: RemoteMangaSource,
    pinned: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Surface.copy(alpha = .7f))
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Browse, null, Modifier.size(20.dp), tint = Ink.Accent)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(source.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildList {
                    add(source.lang.uppercase())
                    if (source.supportsLatest) add("Popular & Latest") else add("Popular")
                }.joinToString(" · "),
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        IconButton(onPin) {
            Icon(Symbols.Pin, if (pinned) "Unpin source" else "Pin source", Modifier.size(18.dp), tint = if (pinned) Ink.Warm else Ink.Muted)
        }
    }
}

@Composable
private fun SourceBrowseScreen(
    state: SourceBrowseState,
    vm: MangaViewModel,
    onBack: () -> Unit,
    onSelectManga: (RemoteMangaSeries) -> Unit,
) {
    var searchText by rememberSaveable(state.source.id) { mutableStateOf(state.query) }
    val focusManager = LocalFocusManager.current
    BackHandler(onBack = onBack)

    Surface(Modifier.fillMaxSize(), color = Ink.Background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Symbols.Back, "Back", tint = Ink.Text) }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(state.source.displayName, style = MaterialTheme.typography.titleLarge, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.source.lang.uppercase(), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                }
            }

            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.mode == SourceFetchType.POPULAR,
                    onClick = { vm.switchSourceMode(SourceFetchType.POPULAR) },
                    label = { Text("Popular") },
                )
                if (state.source.supportsLatest) {
                    FilterChip(
                        selected = state.mode == SourceFetchType.LATEST,
                        onClick = { vm.switchSourceMode(SourceFetchType.LATEST) },
                        label = { Text("Latest") },
                    )
                }
                FilterChip(
                    selected = state.mode == SourceFetchType.SEARCH,
                    onClick = {
                        if (searchText.isNotBlank()) vm.switchSourceMode(SourceFetchType.SEARCH, searchText)
                    },
                    label = { Text("Search") },
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Ink.Surface)
                    .padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Search, null, Modifier.size(18.dp), tint = Ink.Muted)
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
                    cursorBrush = SolidColor(Ink.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focusManager.clearFocus()
                        if (searchText.isNotBlank()) vm.switchSourceMode(SourceFetchType.SEARCH, searchText)
                    }),
                    decorationBox = { field ->
                        if (searchText.isEmpty()) Text("Search ${state.source.displayName}…", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                        field()
                    },
                )
                if (searchText.isNotEmpty()) {
                    IconButton({ searchText = ""; vm.switchSourceMode(SourceFetchType.POPULAR) }) {
                        Icon(Symbols.Cancel, "Clear", Modifier.size(18.dp), tint = Ink.Muted)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (state.error != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(state.error, color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(state.items, key = { "${state.source.id}:${it.remoteId}" }) { manga ->
                    Column(Modifier.clickable { onSelectManga(manga) }) {
                        Box {
                            BrowseRemoteCover(manga, vm, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                            if (manga.inLibrary) {
                                Surface(
                                    color = Ink.Background.copy(alpha = .9f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp),
                                ) {
                                    Text("In library", color = Ink.Accent, fontSize = 9.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(manga.title, color = Ink.Text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        when {
                            state.loading -> CircularProgressIndicator(Modifier.size(22.dp), color = Ink.Accent, strokeWidth = 2.dp)
                            state.hasNextPage -> OutlinedButton(onClick = vm::loadMoreSourcePage, shape = RoundedCornerShape(14.dp)) {
                                Text("Load more")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MangaDownloadsTab(
    vm: MangaViewModel,
    downloads: List<MangaChapterWithSeries>,
    downloadProgress: Map<String, MangaDownloadProgress>,
    incognito: Boolean,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val activeQueue = remember(downloads) { downloads.filter { it.chapter.isDownloadActive || it.chapter.localState == MangaChapterEntity.FAILED } }
    val readyChapters = remember(downloads) { downloads.filter { it.chapter.localState == MangaChapterEntity.READY } }
    val readyBySeries = remember(readyChapters) {
        readyChapters.groupBy { it.series }.entries
            .filter { it.key != null }
            .map { (series, list) -> series!! to list }
            .sortedByDescending { it.second.sumOf { c -> c.chapter.localBytes } }
    }
    val totalBytes = remember(readyChapters) { readyChapters.sumOf { it.chapter.localBytes.coerceAtLeast(0L) } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = insets.calculateTopPadding() + 14.dp,
            bottom = insets.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", contentType = "header") {
            MangaTabHeader(
                title = "Downloads",
                incognito = incognito,
                onSwitchMode = onSwitchMode,
                onSettings = onSettings,
            )
        }

        item(key = "summary", contentType = "summary") {
            Surface(
                color = Ink.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .55f)),
            ) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${readyChapters.size} offline chapters", style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                        val detail = buildString {
                            append(formatBytes(totalBytes))
                            if (activeQueue.any { it.chapter.isDownloadActive }) {
                                append(" · ${activeQueue.count { it.chapter.isDownloadActive }} in queue")
                            }
                        }
                        Text(detail, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (activeQueue.any { it.chapter.isDownloadActive }) {
                        TextButton(vm::cancelAllDownloads) {
                            Text("Cancel all", color = Ink.Error)
                        }
                    }
                }
            }
        }

        if (activeQueue.isNotEmpty()) {
            item(key = "queue-title", contentType = "section") {
                Text("Download queue", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
            }
            items(activeQueue, key = { "q:${it.chapter.id}" }, contentType = { "queue-row" }) { entry ->
                val ch = entry.chapter
                val series = entry.series
                val prog = downloadProgress[ch.id]
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Ink.Surface.copy(alpha = .75f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(series?.title ?: "Manga", color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    ch.localState == MangaChapterEntity.FAILED -> "${ch.name} · Failed"
                                    prog != null && prog.totalPages > 0 -> "${ch.name} · ${prog.completedPages}/${prog.totalPages} pages"
                                    ch.localState == MangaChapterEntity.RUNNING -> "${ch.name} · Downloading…"
                                    else -> "${ch.name} · Queued"
                                },
                                color = if (ch.localState == MangaChapterEntity.FAILED) Ink.Error else Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (ch.localState == MangaChapterEntity.FAILED) {
                            TextButton({ vm.downloadChapter(ch.id) }) { Text("Retry") }
                        }
                        IconButton({ vm.cancelChapterDownload(ch.id) }) {
                            Icon(Symbols.Close, "Cancel download", Modifier.size(18.dp), tint = Ink.Muted)
                        }
                    }
                    if (ch.isDownloadActive) {
                        if (prog != null && prog.totalPages > 0) {
                            LinearProgressIndicator(
                                progress = { (prog.completedPages.toFloat() / prog.totalPages).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                                color = Ink.Accent,
                                trackColor = Ink.Line,
                                drawStopIndicator = {},
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Line)
                        }
                    }
                }
            }
        }

        if (readyBySeries.isNotEmpty()) {
            item(key = "offline-title", contentType = "section") {
                Text("Saved on this device", color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
            }
            items(readyBySeries, key = { "dl-series:${it.first.id}" }, contentType = { "series-dl" }) { (series, chList) ->
                val bytes = chList.sumOf { it.chapter.localBytes.coerceAtLeast(0L) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Ink.Surface.copy(alpha = .7f))
                        .clickable { vm.openSeriesDetail(series.id) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(42.dp).height(60.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(series.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${chList.size} chapter${if (chList.size == 1) "" else "s"} · ${formatBytes(bytes)}",
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton({ vm.deleteSeriesDownloads(series.id) }) {
                        Icon(Symbols.Delete, "Delete series downloads", Modifier.size(19.dp), tint = Ink.Muted)
                    }
                }
            }
        } else if (activeQueue.isEmpty()) {
            item(key = "empty-dl", contentType = "empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No offline chapters", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                    Spacer(Modifier.height(10.dp))
                    Text("Download chapters from any series to read seamlessly when Suwayomi is offline.", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
fun ChapterDownloadButton(
    chapter: MangaChapterEntity,
    progress: MangaDownloadProgress?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    when (chapter.localState) {
        MangaChapterEntity.READY -> IconButton(onDelete) {
            Icon(Symbols.Downloaded, "Remove offline chapter", Modifier.size(20.dp), tint = Ink.Accent)
        }
        MangaChapterEntity.RUNNING, MangaChapterEntity.QUEUED -> IconButton(onCancel) {
            if (progress != null && progress.totalPages > 0) {
                CircularProgressIndicator(
                    progress = { (progress.completedPages.toFloat() / progress.totalPages).coerceIn(0f, 1f) },
                    modifier = Modifier.size(20.dp),
                    color = Ink.Warm,
                    trackColor = Ink.Line,
                    strokeWidth = 2.dp,
                )
            } else {
                CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Warm, strokeWidth = 2.dp)
            }
        }
        MangaChapterEntity.FAILED -> IconButton(onDownload) {
            Icon(Symbols.Refresh, "Retry download", Modifier.size(19.dp), tint = Ink.Error)
        }
        else -> IconButton(onDownload) {
            Icon(Symbols.Download, "Download chapter", Modifier.size(20.dp), tint = Ink.Muted)
        }
    }
}

@Composable
private fun MangaBottomTabs(
    selected: MangaDestination,
    activeDownloads: Int,
    select: (MangaDestination) -> Unit,
) {
    Surface(color = Ink.Background.copy(alpha = .98f)) {
        Column {
            HorizontalDivider(color = Ink.Line.copy(alpha = .6f), thickness = .5.dp)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp)) {
                MangaDestination.entries.forEach { dest ->
                    val active = selected == dest
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Tab, onClick = { select(dest) })
                            .semantics { this.selected = active }
                            .padding(vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            Icon(
                                when (dest) {
                                    MangaDestination.LIBRARY -> Symbols.Manga
                                    MangaDestination.UPDATES -> Symbols.Updates
                                    MangaDestination.BROWSE -> Symbols.Browse
                                    MangaDestination.DOWNLOADS -> Symbols.Download
                                },
                                null,
                                Modifier.size(22.dp),
                                tint = if (active) Ink.Accent else Ink.Muted,
                            )
                            if (dest == MangaDestination.DOWNLOADS && activeDownloads > 0) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 5.dp, y = (-3).dp)
                                        .size(7.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Ink.Warm),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(dest.label, color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
