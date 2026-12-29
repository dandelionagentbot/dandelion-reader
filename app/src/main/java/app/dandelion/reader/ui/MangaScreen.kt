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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.R
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.formatLocalizedRelativeDate
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.localmanga.LocalExtensionRepo
import app.dandelion.reader.network.RemoteMangaExtension
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.RemoteMangaSource
import app.dandelion.reader.network.SourceFetchType
import app.dandelion.reader.network.SuwayomiLibraryUpdateStatus
import app.dandelion.reader.network.SuwayomiServerDownloadStatus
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

private const val ALL_LANGUAGES = "__all__"

internal fun formatLanguageFilterLabel(lang: String, appLang: AppLanguage = AppI18n.currentLanguage): String = when (lang) {
    ALL_LANGUAGES -> tr("All languages", "Todos los idiomas", appLang)
    "all" -> "MULTI"
    "localsourcelang" -> "LOCAL"
    else -> lang.uppercase(Locale.ROOT)
}

@Composable
fun MangaModeIcon(
    localMode: Boolean,
    tint: Color,
    size: Dp = 22.dp,
    contentDescription: String? = null,
    badgeRingColor: Color = Ink.Background,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Icon(Symbols.Manga, contentDescription, tint = tint, modifier = Modifier.size(size))
        val badgeSize = if (size >= 20.dp) 11.dp else 9.dp
        val badgeColor = if (localMode) Ink.Warm else Ink.Accent
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 3.dp, y = 2.dp)
                .size(badgeSize)
                .clip(RoundedCornerShape(3.dp))
                .background(badgeColor)
                .border(1.dp, badgeRingColor, RoundedCornerShape(3.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (localMode) "L" else "S",
                color = Ink.OnAccent,
                fontSize = if (size >= 20.dp) 6.5.sp else 5.5.sp,
                lineHeight = if (size >= 20.dp) 7.sp else 6.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun AppScreenHeader(
    title: String,
    activeMode: AppMode,
    onSwitchMode: ((AppMode) -> Unit)?,
    mangaLocalMode: Boolean = true,
    badge: (@Composable () -> Unit)? = null,
    leadingActions: (@Composable RowScope.() -> Unit)? = null,
    trailingActions: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                title,
                color = Ink.Text,
                style = MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            badge?.invoke()
        }
        leadingActions?.invoke(this)
        if (onSwitchMode != null) {
            val target = if (activeMode == AppMode.BOOKS) AppMode.MANGA else AppMode.BOOKS
            val targetLabel = target.localizedLabel()
            IconButton({ onSwitchMode(target) }) {
                if (target == AppMode.MANGA) {
                    MangaModeIcon(
                        localMode = mangaLocalMode,
                        tint = Ink.Text,
                        size = 22.dp,
                        contentDescription = t("Switch to $targetLabel mode", "Cambiar al modo $targetLabel"),
                    )
                } else {
                    Icon(Symbols.Book, t("Switch to $targetLabel mode", "Cambiar al modo $targetLabel"), tint = Ink.Text, modifier = Modifier.size(22.dp))
                }
            }
        }
        trailingActions()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MangaMainScreen(
    vm: MangaViewModel,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    onDisplayFilter: () -> Unit,
    onImportLocalComic: () -> Unit = {},
    onAddLocalComicFolder: () -> Unit = {},
) {
    val ui by vm.libraryUi.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val serverUpdateStatus by vm.serverUpdateStatus.collectAsStateWithLifecycle()
    val serverDownloadStatus by vm.serverDownloadStatus.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val updates by vm.updates.collectAsStateWithLifecycle()
    val updatesRefreshing by vm.updatesRefreshing.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val downloadProgress by vm.downloadProgress.collectAsStateWithLifecycle()
    val sourceBrowse by vm.sourceBrowse.collectAsStateWithLifecycle()
    val activeDetailId by vm.activeDetailSeriesId.collectAsStateWithLifecycle()
    val migration by vm.migrationState.collectAsStateWithLifecycle()
    var showServerQueueSheet by rememberSaveable { mutableStateOf(false) }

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
                    localMode = prefs.mangaLocalMode,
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
                            serverUpdateStatus = serverUpdateStatus,
                            localMode = prefs.mangaLocalMode,
                            incognito = prefs.mangaIncognito,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                            onDisplayFilter = onDisplayFilter,
                            onImportLocalComic = onImportLocalComic,
                            onAddLocalComicFolder = onAddLocalComicFolder,
                        )
                        MangaDestination.UPDATES -> MangaUpdatesTab(
                            vm = vm,
                            updates = updates,
                            refreshing = updatesRefreshing,
                            serverUpdateStatus = serverUpdateStatus,
                            localMode = prefs.mangaLocalMode,
                            incognito = prefs.mangaIncognito,
                            downloadProgress = downloadProgress,
                            insets = insets,
                            onSwitchMode = onSwitchMode,
                            onSettings = onSettings,
                        )
                        MangaDestination.BROWSE -> MangaBrowseTab(
                            vm = vm,
                            isActive = activeTab == MangaDestination.BROWSE,
                            localMode = prefs.mangaLocalMode,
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
                            serverDownloadStatus = serverDownloadStatus,
                            localMode = prefs.mangaLocalMode,
                            incognito = prefs.mangaIncognito,
                            insets = insets,
                            onOpenServerQueue = {
                                if (!prefs.mangaLocalMode) {
                                    vm.refreshServerDownloadStatus()
                                    showServerQueueSheet = true
                                }
                            },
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

        // Source Browse screen overlay (animated transition + predictive back)
        AnimatedOverlayScreen(sourceBrowse) { browse ->
            SourceBrowseScreen(
                state = browse,
                vm = vm,
                onBack = vm::closeSource,
                onSelectManga = vm::openRemoteSeriesDetail,
            )
        }

        // Series Detail screen overlay (animated transition + predictive back)
        AnimatedOverlayScreen(activeDetailId) {
            MangaSeriesDetailScreen(
                vm = vm,
                allCategories = ui.allCategories,
                onBack = vm::closeSeriesDetail,
            )
        }

        // Migration screen overlay (animated transition + predictive back)
        AnimatedOverlayScreen(migration) { mig ->
            MangaMigrateScreen(
                state = mig,
                vm = vm,
                onBack = vm::closeMigration,
            )
        }

        if (showServerQueueSheet && !prefs.mangaLocalMode) {
            ServerDownloadQueueSheet(
                status = serverDownloadStatus,
                onRefresh = vm::refreshServerDownloadStatus,
                onStart = vm::startServerDownloader,
                onStop = vm::stopServerDownloader,
                onClear = vm::clearServerDownloader,
                onDequeue = vm::dequeueServerDownload,
                dismiss = { showServerQueueSheet = false },
            )
        }
    }
}

@Composable
private fun MangaTabHeader(
    title: String,
    localMode: Boolean,
    incognito: Boolean,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    leadingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    AppScreenHeader(
        title = title,
        activeMode = AppMode.MANGA,
        onSwitchMode = onSwitchMode,
        mangaLocalMode = localMode,
        badge = if (incognito) {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Symbols.Incognito, t("Incognito active", "Modo incógnito activo"), Modifier.size(14.dp), tint = Ink.Warm)
                    Text(t("Incognito", "Incógnito"), color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                }
            }
        } else null,
        leadingActions = leadingActions,
        trailingActions = {
            IconButton(onSettings) {
                Icon(Symbols.Settings, t("Manga settings", "Ajustes de manga"), tint = Ink.Text, modifier = Modifier.size(22.dp))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun MangaLibraryTab(
    vm: MangaViewModel,
    ui: MangaLibraryUi,
    sync: MangaSyncStatus,
    serverUpdateStatus: SuwayomiLibraryUpdateStatus,
    localMode: Boolean,
    incognito: Boolean,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
    onDisplayFilter: () -> Unit,
    onImportLocalComic: () -> Unit = {},
    onAddLocalComicFolder: () -> Unit = {},
) {
    val context = LocalContext.current
    val localRepos by vm.localRepos.collectAsStateWithLifecycle()
    val importingLocalComic by vm.importingLocalComic.collectAsStateWithLifecycle()
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = sync.active,
        isRefreshingNow = { vm.sync.value.active },
    )
    val gridColumns = ui.gridColumns
    val isCompactList = gridColumns == 0
    val gridState = rememberSaveable(ui.selectedCategoryId ?: -1, saver = LazyGridState.Saver) { LazyGridState() }
    val listState = rememberSaveable(ui.selectedCategoryId ?: -1, saver = LazyListState.Saver) { LazyListState() }

    PullToRefreshBox(
        isRefreshing = sync.active,
        onRefresh = vm::refreshLibraryManual,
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
            var addMenuExpanded by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth()) {
                MangaTabHeader(
                    title = "Manga",
                    localMode = localMode,
                    incognito = incognito,
                    onSwitchMode = onSwitchMode,
                    onSettings = onSettings,
                    leadingActions = {
                        Box {
                            IconButton({ addMenuExpanded = true }, enabled = !importingLocalComic) {
                                if (importingLocalComic) {
                                    CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                                } else {
                                    Icon(Symbols.Add, t("Add local comic or folder", "Añadir cómic o carpeta local"), tint = Ink.Accent, modifier = Modifier.size(22.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = addMenuExpanded,
                                onDismissRequest = { addMenuExpanded = false },
                                containerColor = Ink.Raised,
                            ) {
                                DropdownMenuItem(
                                    text = { Text(t("Import comic (CBZ / CBR / PDF / EPUB)", "Importar cómic (CBZ / CBR / PDF / EPUB)"), color = Ink.Text) },
                                    leadingIcon = { Icon(Symbols.File, null, Modifier.size(18.dp), tint = Ink.Muted) },
                                    onClick = { addMenuExpanded = false; onImportLocalComic() },
                                )
                                DropdownMenuItem(
                                    text = { Text(t("Add comic folder", "Añadir carpeta de cómics"), color = Ink.Text) },
                                    leadingIcon = { Icon(Symbols.FolderAdd, null, Modifier.size(18.dp), tint = Ink.Accent) },
                                    onClick = { addMenuExpanded = false; onAddLocalComicFolder() },
                                )
                            }
                        }
                    },
                )

                Spacer(Modifier.height(16.dp))

                SearchField(
                    state = vm.searchState,
                    placeholder = t("Search title, author, genre…", "Buscar título, autor, género…"),
                    onFilters = onDisplayFilter,
                    filterActive = ui.filter.hasActiveFilters,
                )

                Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Editorial underline tab strip for Suwayomi shelves (matching Desktop)
                    val displayCategories = remember(ui.visibleCategories, ui.countByCategory) {
                        val nonDefaultPresent = ui.visibleCategories.any { !it.isDefault }
                        ui.visibleCategories.filterNot { cat ->
                            nonDefaultPresent && cat.isDefault && (ui.countByCategory[cat.id] ?: 0) == 0
                        }
                    }
                    if (displayCategories.isNotEmpty() || ui.allCategories.isNotEmpty()) {
                        val allLabel = t("All", "Todo")
                        val shelfTabs = remember(displayCategories, ui.showAllShelf, ui.allLibraryCount, ui.countByCategory, allLabel) {
                            buildList {
                                if (ui.showAllShelf) {
                                    add(EditorialTab(key = "all", label = allLabel, count = ui.allLibraryCount))
                                }
                                displayCategories.forEach { cat ->
                                    add(EditorialTab(key = cat.id.toString(), label = cat.name, count = ui.countByCategory[cat.id] ?: 0))
                                }
                            }
                        }
                        EditorialScrollableTabBar(
                            tabs = shelfTabs,
                            selectedKey = ui.selectedCategoryId?.toString() ?: "all",
                            onSelect = { key ->
                                vm.selectCategory(if (key == "all") null else key.toIntOrNull())
                            },
                        )
                    }

                    // Active filters / Offline / Pending sync / Live server update / Error status row
                    if (ui.filter.hasActiveFilters || !ui.online || ui.pendingSyncCount > 0 || serverUpdateStatus.isRunning || sync.error != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ui.filter.hasActiveFilters) {
                                val lang = LocalAppLanguage.current
                                val activeFilters = buildList {
                                    if (ui.filter.unreadOnly) {
                                        add(ActiveFilterItem(tr("Unread", "Sin leer", lang), tr("Clear unread filter", "Quitar filtro sin leer", lang)) { vm.setUnreadOnly(false) })
                                    }
                                    if (ui.filter.downloadedOnly) {
                                        add(ActiveFilterItem(tr("Downloaded", "Descargados", lang), tr("Clear downloaded filter", "Quitar filtro descargados", lang)) { vm.setDownloadedOnly(false) })
                                    }
                                    if (ui.filter.bookmarkedOnly) {
                                        add(ActiveFilterItem(tr("Bookmarked", "Marcados", lang), tr("Clear bookmarked filter", "Quitar filtro marcados", lang)) { vm.setBookmarkedOnly(false) })
                                    }
                                    if (ui.filter.status != MangaStatusFilter.ALL) {
                                        add(ActiveFilterItem(ui.filter.status.localizedLabel(), tr("Clear status filter", "Quitar filtro estado", lang)) { vm.setStatusFilter(MangaStatusFilter.ALL) })
                                    }
                                    if (ui.filter.sourceName.isNotBlank()) {
                                        add(ActiveFilterItem(ui.filter.sourceName, tr("Clear source filter", "Quitar filtro fuente", lang)) { vm.setSourceFilter("") })
                                    }
                                }
                                InlineActiveFilterBar(activeFilters)
                            }
                            if (serverUpdateStatus.isRunning) {
                                ServerUpdateProgressBanner(serverUpdateStatus, localMode = localMode)
                            }
                            if (!ui.online) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Symbols.CloudOff, null, Modifier.size(15.dp), tint = Ink.Muted)
                                    Spacer(Modifier.width(8.dp))
                                    val text = if (ui.pendingSyncCount > 0) t("Offline · ${ui.pendingSyncCount} updates queued", "Sin conexión · ${ui.pendingSyncCount} actualizaciones en cola") else t("Offline · cached library", "Sin conexión · biblioteca en caché")
                                    Text(text, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            } else if (ui.pendingSyncCount > 0) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Symbols.Refresh, null, Modifier.size(14.dp), tint = Ink.Warm)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        t(
                                            "${ui.pendingSyncCount} offline progress updates waiting to sync",
                                            "${ui.pendingSyncCount} actualizaciones de progreso pendientes de sincronizar",
                                        ),
                                        color = Ink.Warm,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = vm::flushPendingSyncNow,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(t("Sync now", "Sincronizar"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                            if (sync.error != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(sync.error.orEmpty(), Modifier.weight(1f), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                    TextButton(if (sync.needsAuthentication) { { vm.editConnection(true) } } else vm::refreshLibraryManual) {
                                        Text(if (sync.needsAuthentication) t("Sign in", "Iniciar sesión") else t("Retry", "Reintentar"))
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
                        val shelfName = ui.visibleCategories.firstOrNull { it.id == ui.selectedCategoryId }?.name ?: t("All series", "Todas las series")
                        Text(
                            if (ui.filter.query.isNotBlank()) t("Search results", "Resultados de búsqueda") else shelfName,
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.Text,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${ui.series.size} · ${ui.filter.sort.localizedLabel()}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Box(Modifier.fillMaxSize()) {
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
                        item(key = "empty", contentType = "empty") { MangaLibraryEmptyState(ui, sync.active, localMode, localRepos.isNotEmpty(), vm, onSettings, onImportLocalComic, onAddLocalComicFolder) }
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
                LazyListFastScrollbar(
                    state = listState,
                    itemCount = ui.series.size,
                    headerCount = 1,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = insets.calculateTopPadding() + 12.dp, bottom = insets.calculateBottomPadding() + 12.dp),
                    labelForItem = { idx -> ui.series.getOrNull(idx)?.series?.title?.trim()?.take(1)?.uppercase().orEmpty() },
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
                    if (ui.series.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                            MangaLibraryEmptyState(ui, sync.active, localMode, localRepos.isNotEmpty(), vm, onSettings, onImportLocalComic, onAddLocalComicFolder)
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
                LazyGridFastScrollbar(
                    state = gridState,
                    itemCount = ui.series.size,
                    headerCount = 1,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = insets.calculateTopPadding() + 12.dp, bottom = insets.calculateBottomPadding() + 12.dp),
                    labelForItem = { idx -> ui.series.getOrNull(idx)?.series?.title?.trim()?.take(1)?.uppercase().orEmpty() },
                )
            }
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
    val lang = LocalAppLanguage.current
    Column {
        Text(t("Continue reading", "Seguir leyendo"), color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onResume, onLongClick = onDetails, onLongClickLabel = t("Series details", "Detalles de la serie")),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(54.dp).height(78.dp))
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                val readCount = (series.totalChapters - series.unreadCount).coerceAtLeast(0)
                val sub = buildList {
                    if (series.totalChapters > 0) add(tr("$readCount/${series.totalChapters} read", "$readCount/${series.totalChapters} leídos", lang))
                    if (series.unreadCount > 0) add(tr("${series.unreadCount} unread", "${series.unreadCount} sin leer", lang)) else add(tr("Caught up", "Al día", lang))
                    if (series.downloadedCount > 0) add(tr("${series.downloadedCount} offline", "${series.downloadedCount} sin conexión", lang))
                }.joinToString(" · ")
                Text(sub, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (series.totalChapters > 0) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (readCount.toFloat() / series.totalChapters.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(2.dp)),
                        color = Ink.Accent,
                        trackColor = Ink.Line,
                        drawStopIndicator = {},
                    )
                }
            }
            Icon(Symbols.Forward, t("Resume reading", "Seguir leyendo"), Modifier.size(22.dp), tint = Ink.Accent)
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
    val lang = LocalAppLanguage.current
    Column(
        Modifier
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = t("Resume series", "Continuar serie"))
            .semantics(mergeDescendants = true) {
                contentDescription = tr("${series.title}, ${series.unreadCount} unread chapters", "${series.title}, ${series.unreadCount} capítulos sin leer", lang)
            },
    ) {
        Box {
            MangaCover(series.id, series.title, series.coverPath, context, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
            // Single flush top-left corner strip combining unread & downloaded counts (zero floating pills)
            if (series.unreadCount > 0 || series.downloadedCount > 0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clip(RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (series.unreadCount > 0) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .background(Ink.Accent)
                                .padding(horizontal = if (dense) 5.dp else 6.dp, vertical = if (dense) 2.dp else 2.5.dp),
                        ) {
                            Text(
                                series.unreadCount.toString(),
                                color = Ink.OnAccent,
                                fontSize = if (dense) 9.sp else 10.sp,
                                lineHeight = if (dense) 11.sp else 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    if (series.downloadedCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .background(Ink.Background.copy(alpha = .90f))
                                .padding(horizontal = if (dense) 5.dp else 6.dp, vertical = if (dense) 2.dp else 2.5.dp),
                        ) {
                            Icon(Symbols.Downloaded, null, Modifier.size(if (dense) 9.dp else 10.dp), tint = Ink.Warm)
                            Text(
                                series.downloadedCount.toString(),
                                color = Ink.Warm,
                                fontSize = if (dense) 9.sp else 10.sp,
                                lineHeight = if (dense) 11.sp else 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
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
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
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
                        Text(t("${series.unreadCount} unread", "${series.unreadCount} sin leer"), color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                    }
                    if (series.downloadedCount > 0) {
                        Text(t("${series.downloadedCount} offline", "${series.downloadedCount} sin conexión"), color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            IconButton(onResume) {
                Icon(Symbols.Forward, t("Resume series", "Continuar serie"), Modifier.size(18.dp), tint = Ink.Accent)
            }
        }
        HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
    }
}

@Composable
private fun MangaLibraryEmptyState(
    ui: MangaLibraryUi,
    syncing: Boolean,
    localMode: Boolean,
    hasRepos: Boolean,
    vm: MangaViewModel,
    onSettings: () -> Unit,
    onImportLocalComic: () -> Unit = {},
    onAddLocalComicFolder: () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                ui.filter.query.isNotBlank() || ui.filter.hasActiveFilters -> t("No matching series", "No hay series que coincidan")
                syncing -> if (localMode) t("Checking installed sources…", "Comprobando fuentes instaladas…") else t("Syncing your shelves…", "Sincronizando tus estanterías…")
                else -> t("This shelf is quiet", "Esta estantería está vacía")
            },
            style = MaterialTheme.typography.headlineMedium,
            color = Ink.Text,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            when {
                ui.filter.query.isNotBlank() || ui.filter.hasActiveFilters -> t("Try clearing a filter or searching another title.", "Prueba a quitar algún filtro o buscar otro título.")
                syncing -> if (localMode) t("Rechecking your library entries for new chapters.", "Comprobando nuevos capítulos en tus series.") else t("Fetching categories and series from Suwayomi.", "Obteniendo categorías y series desde Suwayomi.")
                localMode && !hasRepos -> t("Import local comics (CBZ, CBR, PDF, EPUB), add a comic folder, or add an extension repository in Manga settings.", "Importa cómics locales (CBZ, CBR, PDF, EPUB), añade una carpeta de cómics o configura un repositorio en Ajustes de manga.")
                localMode -> t("Import local comics/folders or install sources in Browse → Extensions.", "Importa cómics o carpetas locales, o instala fuentes en Explorar → Extensiones.")
                else -> t("Import local comics/folders, browse sources, or pull down to refresh.", "Importa cómics o carpetas locales, explora fuentes o desliza hacia abajo para actualizar.")
            },
            color = Ink.Muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (ui.filter.hasActiveFilters) {
            Spacer(Modifier.height(14.dp))
            TextButton(vm::clearFilters) { Text(t("Clear filters", "Quitar filtros")) }
        } else if (!syncing && ui.allLibraryCount == 0) {
            Spacer(Modifier.height(16.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = onAddLocalComicFolder, shape = RoundedCornerShape(12.dp)) {
                        Icon(Symbols.FolderAdd, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Add folder", "Añadir carpeta"))
                    }
                    FilledTonalButton(onClick = onImportLocalComic, shape = RoundedCornerShape(12.dp)) {
                        Icon(Symbols.File, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Import comic", "Importar cómic"))
                    }
                }
                if (localMode) {
                    if (!hasRepos) {
                        OutlinedButton(onClick = onSettings, shape = RoundedCornerShape(12.dp)) {
                            Text(t("Open Manga settings", "Abrir ajustes de manga"))
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                vm.requestBrowseSection(BrowseSection.EXTENSIONS)
                                vm.destination(MangaDestination.BROWSE)
                            },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(t("Browse extensions", "Ver extensiones"))
                        }
                    }
                }
            }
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
internal fun BrowseRemoteCover(
    remote: RemoteMangaSeries,
    vm: MangaViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var cachedFile by remember(remote.remoteId, remote.thumbnailUrl, remote.sourceId) { mutableStateOf<File?>(null) }
    LaunchedEffect(remote.remoteId, remote.thumbnailUrl, remote.sourceId) {
        cachedFile = vm.repository.loadBrowseThumbnail(remote.remoteId, remote.thumbnailUrl, remote.sourceId)
    }
    MangaCover(
        id = "remote:${remote.remoteId}",
        title = remote.title,
        coverPath = cachedFile?.path,
        context = context,
        modifier = modifier,
    )
}

@Composable
private fun ServerUpdateProgressBanner(status: SuwayomiLibraryUpdateStatus, localMode: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Symbols.Updates, null, Modifier.size(14.dp), tint = Ink.Accent)
            Spacer(Modifier.width(8.dp))
            val progressText = if (localMode) {
                if (status.totalJobs > 0) {
                    t("Checking sources · ${status.finishedJobs}/${status.totalJobs}", "Comprobando fuentes · ${status.finishedJobs}/${status.totalJobs}")
                } else {
                    t("Checking installed sources…", "Comprobando fuentes instaladas…")
                }
            } else {
                if (status.totalJobs > 0) {
                    t("Updating library on Suwayomi · ${status.finishedJobs}/${status.totalJobs}", "Actualizando biblioteca en Suwayomi · ${status.finishedJobs}/${status.totalJobs}")
                } else {
                    t("Updating library on Suwayomi…", "Actualizando biblioteca en Suwayomi…")
                }
            }
            Text(progressText, color = Ink.Text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (status.failedJobs > 0) {
                Text(t("${status.failedJobs} failed", "${status.failedJobs} fallidas"), color = Ink.Error, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (status.totalJobs > 0) {
            LinearProgressIndicator(
                progress = { (status.finishedJobs.toFloat() / status.totalJobs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                color = Ink.Accent,
                trackColor = Ink.Line.copy(alpha = .5f),
                drawStopIndicator = {},
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                color = Ink.Accent,
                trackColor = Ink.Line.copy(alpha = .5f),
            )
        }
    }
}

@Composable
internal fun RemoteSourceIcon(
    keyId: String,
    iconUrl: String?,
    fallback: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    vm: MangaViewModel,
    modifier: Modifier = Modifier.size(28.dp),
) {
    val context = LocalContext.current
    var cachedFile by remember(keyId, iconUrl) { mutableStateOf<File?>(null) }
    var loaded by remember(keyId, iconUrl) { mutableStateOf(false) }
    LaunchedEffect(keyId, iconUrl) {
        cachedFile = if (!iconUrl.isNullOrBlank()) {
            vm.repository.loadBrowseThumbnail(keyId.hashCode(), iconUrl)
        } else null
    }
    Box(
        modifier.clip(RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            Icon(fallback, null, Modifier.size(20.dp), tint = tint)
        }
        val file = cachedFile
        if (file != null) {
            val request = remember(file.path, context) {
                ImageRequest.Builder(context)
                    .data(file)
                    .memoryCacheKey("icon:$keyId:${file.path}")
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaUpdatesTab(
    vm: MangaViewModel,
    updates: List<MangaChapterWithSeries>,
    refreshing: Boolean,
    serverUpdateStatus: SuwayomiLibraryUpdateStatus,
    localMode: Boolean,
    incognito: Boolean,
    downloadProgress: Map<String, MangaDownloadProgress>,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = refreshing,
        isRefreshingNow = { vm.updatesRefreshing.value },
    )
    val lang = LocalAppLanguage.current
    val grouped = remember(updates, lang) {
        val earlierLabel = tr("Earlier", "Antes", lang)
        updates.groupBy { entry ->
            val ts = entry.chapter.fetchedAt.takeIf { it > 0L } ?: entry.chapter.uploadDate
            if (ts <= 0L) earlierLabel
            else runCatching { formatLocalizedRelativeDate(ts, includeYear = true, lang = lang) }.getOrElse { earlierLabel }
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { vm.refreshUpdates(triggerServerUpdate = true) },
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
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MangaTabHeader(
                        title = t("Updates", "Novedades"),
                        localMode = localMode,
                        incognito = incognito,
                        onSwitchMode = onSwitchMode,
                        onSettings = onSettings,
                    )
                    if (serverUpdateStatus.isRunning) {
                        ServerUpdateProgressBanner(serverUpdateStatus, localMode = localMode)
                    }
                }
            }
            if (updates.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("No recent updates", "No hay novedades recientes"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (localMode) t("Tap refresh to check your installed sources for new chapters.", "Pulsa actualizar para buscar capítulos nuevos en tus fuentes instaladas.")
                            else t("Tap refresh to check Suwayomi for newly fetched chapters.", "Pulsa actualizar para comprobar si hay capítulos nuevos en Suwayomi."),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(onClick = { vm.refreshUpdates(triggerServerUpdate = true) }, shape = RoundedCornerShape(14.dp)) {
                            Text(t("Check for updates", "Buscar novedades"))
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
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { vm.openChapterInReader(series.id, ch.id) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MangaCover(
                                    series.id,
                                    series.title,
                                    series.coverPath,
                                    context,
                                    Modifier.width(44.dp).height(64.dp).clickable { vm.openSeriesDetail(series.id) },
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
                            HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaBrowseTab(
    vm: MangaViewModel,
    isActive: Boolean,
    localMode: Boolean,
    pinnedSourceIds: Set<String>,
    incognito: Boolean,
    insets: PaddingValues,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val loading by vm.sourcesLoading.collectAsStateWithLifecycle()
    val error by vm.sourcesError.collectAsStateWithLifecycle()
    val extensions by vm.extensions.collectAsStateWithLifecycle()
    val extensionsLoading by vm.extensionsLoading.collectAsStateWithLifecycle()
    val extensionsError by vm.extensionsError.collectAsStateWithLifecycle()
    val busyPkgs by vm.extensionBusyPkgs.collectAsStateWithLifecycle()
    val localRepos by vm.localRepos.collectAsStateWithLifecycle()
    val librarySeries by vm.allLibrarySeries.collectAsStateWithLifecycle()
    val section by vm.browseSection.collectAsStateWithLifecycle()
    val globalActive by vm.globalSearchActive.collectAsStateWithLifecycle()
    val globalResults by vm.globalSearchResults.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    val searchState = rememberTextFieldState()
    val searchInput = searchState.text.toString()
    var selectedLang by rememberSaveable { mutableStateOf(ALL_LANGUAGES) }
    val extSearchState = rememberTextFieldState()
    val extSearchInput = extSearchState.text.toString()
    var extSelectedLang by rememberSaveable { mutableStateOf(ALL_LANGUAGES) }
    val migrateSearchState = rememberTextFieldState()
    val migrateSearchInput = migrateSearchState.text.toString()
    var expandedMigrateSource by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingUninstallExt by remember { mutableStateOf<RemoteMangaExtension?>(null) }
    val latestGlobalActive by rememberUpdatedState(globalActive)

    LaunchedEffect(searchState) {
        snapshotFlow { searchState.text.toString() }
            .distinctUntilChanged()
            .collect { text ->
                if (text.isBlank() && latestGlobalActive) vm.clearGlobalSearch()
            }
    }

    LaunchedEffect(isActive) {
        if (isActive) {
            if (sources.isEmpty() && !loading) vm.loadSources()
            if (extensions.isEmpty() && !extensionsLoading) vm.loadExtensions(refreshOnline = false)
        }
    }

    val uniqueExtensions = remember(extensions) { extensions.distinctBy { it.pkgName } }
    val outdatedExtensions = remember(uniqueExtensions) { uniqueExtensions.filter { it.isInstalled && it.hasUpdate } }
    val languages = remember(sources) {
        (listOf(ALL_LANGUAGES) + sources.map { it.lang.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.distinct().sorted()).distinct()
    }
    val filteredSources = remember(sources, searchInput, selectedLang, globalActive) {
        val needle = normalizeSearch(searchInput)
        sources.filter { src ->
            val langMatch = selectedLang == ALL_LANGUAGES || src.lang.equals(selectedLang, ignoreCase = true)
            val textMatch = globalActive || needle.isBlank() ||
                normalizeSearch(src.displayName).contains(needle) ||
                normalizeSearch(src.lang).contains(needle)
            langMatch && textMatch
        }
    }
    val pinnedSources = remember(filteredSources, pinnedSourceIds) { filteredSources.filter { it.id in pinnedSourceIds } }
    val otherSources = remember(filteredSources, pinnedSourceIds) { filteredSources.filter { it.id !in pinnedSourceIds } }

    val extLanguages = remember(uniqueExtensions) {
        (listOf(ALL_LANGUAGES) + uniqueExtensions.map { it.lang.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.distinct().sorted()).distinct()
    }
    val filteredExtensions = remember(uniqueExtensions, extSearchInput, extSelectedLang) {
        val needle = normalizeSearch(extSearchInput)
        uniqueExtensions.filter { ext ->
            val langMatch = extSelectedLang == ALL_LANGUAGES || ext.lang.equals(extSelectedLang, ignoreCase = true)
            val textMatch = needle.isBlank() ||
                normalizeSearch(ext.name).contains(needle) ||
                normalizeSearch(ext.pkgName).contains(needle) ||
                normalizeSearch(ext.lang).contains(needle)
            langMatch && textMatch
        }
    }
    val filteredOutdated = remember(filteredExtensions) { filteredExtensions.filter { it.isInstalled && it.hasUpdate } }
    val filteredInstalled = remember(filteredExtensions) { filteredExtensions.filter { it.isInstalled && !it.hasUpdate } }
    val filteredAvailable = remember(filteredExtensions) { filteredExtensions.filter { !it.isInstalled } }

    val appLang = LocalAppLanguage.current
    val installedSourceIds = remember(sources) { sources.map { it.id }.toSet() }
    val migrateGroups = remember(librarySeries, installedSourceIds, migrateSearchInput, appLang) {
        val needle = normalizeSearch(migrateSearchInput)
        librarySeries
            .groupBy { it.sourceId.ifBlank { it.sourceName.ifBlank { "unknown" } } }
            .mapNotNull { (key, list) ->
                val displayName = list.firstOrNull { it.sourceName.isNotBlank() }?.sourceName ?: tr("Unknown provider ($key)", "Fuente desconocida ($key)", appLang)
                val missing = key.isBlank() || key == "unknown" || (installedSourceIds.isNotEmpty() && key !in installedSourceIds)
                val sorted = list.sortedBy { normalizeSearch(it.title) }
                val filtered = if (needle.isBlank() || normalizeSearch(displayName).contains(needle)) {
                    sorted
                } else {
                    sorted.filter { normalizeSearch(it.title).contains(needle) }
                }
                if (filtered.isEmpty()) null else Triple(key, displayName to missing, filtered)
            }
            .sortedWith(compareByDescending<Triple<String, Pair<String, Boolean>, List<MangaSeriesEntity>>> { it.second.second }
                .thenByDescending { it.third.size }
                .thenBy { it.second.first.lowercase() })
    }

    val browseRefreshing = if (section == BrowseSection.EXTENSIONS) extensionsLoading else loading
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = browseRefreshing,
        isRefreshingNow = {
            if (vm.browseSection.value == BrowseSection.EXTENSIONS) vm.extensionsLoading.value
            else vm.sourcesLoading.value
        },
    )

    PullToRefreshBox(
        isRefreshing = browseRefreshing,
        onRefresh = {
            when (section) {
                BrowseSection.EXTENSIONS -> vm.loadExtensions(refreshOnline = true)
                else -> vm.loadSources()
            }
        },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = browseRefreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding()),
                containerColor = Ink.Raised,
                color = Ink.Accent,
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = insets.calculateTopPadding() + 14.dp,
                bottom = insets.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.Top,
        ) {
            item(key = "header", contentType = "header") {
                Box(Modifier.padding(bottom = 16.dp)) {
                    MangaTabHeader(
                        title = t("Browse", "Explorar"),
                        localMode = localMode,
                        incognito = incognito,
                        onSwitchMode = onSwitchMode,
                        onSettings = onSettings,
                    )
                }
            }

        // Section switcher: editorial underline tabs (Sources | Extensions | Migrate)
        item(key = "browse-sections", contentType = "sections") {
            val warmColor = Ink.Warm
            val browseTabs = BrowseSection.entries.map { tab ->
                EditorialTab(
                    key = tab.name,
                    label = tab.localizedLabel(),
                    count = if (tab == BrowseSection.EXTENSIONS && outdatedExtensions.isNotEmpty()) outdatedExtensions.size else null,
                    countTint = if (tab == BrowseSection.EXTENSIONS && outdatedExtensions.isNotEmpty()) warmColor else null,
                )
            }
            EditorialEqualTabBar(
                tabs = browseTabs,
                selectedKey = section.name,
                onSelect = { key -> BrowseSection.entries.firstOrNull { it.name == key }?.let(vm::requestBrowseSection) },
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }

        when (section) {
            BrowseSection.SOURCES -> {
                item(key = "search", contentType = "search") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        SearchField(
                            state = searchState,
                            placeholder = t("Search sources or titles…", "Buscar fuentes o títulos…"),
                            onSearch = {
                                val q = searchState.text.toString()
                                if (q.isNotBlank()) vm.runGlobalSearch(q)
                            },
                            onClear = vm::clearGlobalSearch,
                            trailing = {
                                val currentQuery = searchState.text.toString()
                                val highlight = globalActive || currentQuery.isNotBlank()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(end = 6.dp),
                                ) {
                                    Box(
                                        Modifier
                                            .width(0.75.dp)
                                            .height(20.dp)
                                            .background(Ink.Line.copy(alpha = .7f)),
                                    )
                                    Row(
                                        Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                if (globalActive) {
                                                    focusManager.clearFocus()
                                                    vm.clearGlobalSearch()
                                                } else if (currentQuery.isNotBlank()) {
                                                    focusManager.clearFocus()
                                                    vm.runGlobalSearch(currentQuery)
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            Symbols.Browse,
                                            t("Global search", "Búsqueda global"),
                                            Modifier.size(15.dp),
                                            tint = if (highlight) Ink.Accent else Ink.Muted,
                                        )
                                        Text(
                                            if (globalActive) t("Sources", "Fuentes") else t("Global", "Global"),
                                            color = if (highlight) Ink.Accent else Ink.Muted,
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                            },
                        )
                    }
                }

                if (globalActive) {
                    itemsIndexed(globalResults, key = { _, it -> "gs:${it.source.id}" }, contentType = { _, _ -> "global-result" }) { idx, result ->
                        val shape = fusedBrowseShape(idx, globalResults.lastIndex)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(Ink.Surface),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(result.source.displayName, color = Ink.Text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                    Text(result.source.lang.uppercase(), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                                }
                                when {
                                    result.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Ink.Accent, trackColor = Ink.Line)
                                    result.error != null -> Text(result.error, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                    result.items.isEmpty() -> Text(t("No results", "Sin resultados"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                    else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(result.items.distinctBy { it.remoteId }.take(15), key = { "${result.source.id}:${it.remoteId}" }) { manga ->
                                            Column(
                                                Modifier.width(96.dp).clickable { vm.openRemoteSeriesDetail(manga) },
                                            ) {
                                                Box {
                                                    BrowseRemoteCover(manga, vm, Modifier.width(96.dp).height(140.dp))
                                                    if (manga.inLibrary) {
                                                        CoverCornerTag(
                                                            shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                                                            modifier = Modifier.align(Alignment.TopStart),
                                                        ) {
                                                            Text(t("In library", "En biblioteca"), color = Ink.Accent, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                            if (idx < globalResults.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    thickness = .5.dp,
                                    color = Ink.Line.copy(alpha = .4f),
                                )
                            }
                        }
                    }
                } else {
                    if (languages.size > 2) {
                        item(key = "langs", contentType = "langs") {
                            LazyRow(
                                modifier = Modifier.padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(languages, key = { "lang:$it" }) { lang ->
                                    BrowseFilterPill(
                                        label = formatLanguageFilterLabel(lang, appLang),
                                        selected = selectedLang == lang,
                                        onClick = { selectedLang = lang },
                                    )
                                }
                            }
                        }
                    }

                    if (error != null) {
                        item(key = "err", contentType = "err") {
                            Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(error.orEmpty(), Modifier.weight(1f), color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                                TextButton(vm::loadSources) { Text(t("Retry", "Reintentar")) }
                            }
                        }
                    }

                    if (pinnedSources.isNotEmpty()) {
                        item(key = "pinned-header", contentType = "section") {
                            Text(
                                t("Pinned sources", "Fuentes fijadas"),
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                            )
                        }
                        itemsIndexed(pinnedSources, key = { _, it -> "pin:${it.id}" }, contentType = { _, _ -> "source" }) { idx, src ->
                            SourceRow(
                                source = src,
                                vm = vm,
                                pinned = true,
                                shape = fusedBrowseShape(idx, pinnedSources.lastIndex),
                                showDivider = idx < pinnedSources.lastIndex,
                                onOpen = { vm.openSource(src) },
                                onPin = { vm.togglePinSource(src.id) },
                            )
                        }
                    }

                    if (otherSources.isNotEmpty()) {
                        item(key = "all-header", contentType = "section") {
                            Text(
                                if (pinnedSources.isNotEmpty()) t("All sources", "Todas las fuentes") else t("Installed sources", "Fuentes instaladas"),
                                color = Ink.Muted,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(top = if (pinnedSources.isNotEmpty()) 18.dp else 4.dp, bottom = 8.dp),
                            )
                        }
                        itemsIndexed(otherSources, key = { _, it -> "src:${it.id}" }, contentType = { _, _ -> "source" }) { idx, src ->
                            SourceRow(
                                source = src,
                                vm = vm,
                                pinned = false,
                                shape = fusedBrowseShape(idx, otherSources.lastIndex),
                                showDivider = idx < otherSources.lastIndex,
                                onOpen = { vm.openSource(src) },
                                onPin = { vm.togglePinSource(src.id) },
                            )
                        }
                    }

                    if (!loading && sources.isEmpty() && error == null) {
                        item(key = "empty-src", contentType = "empty") {
                            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(t("No sources installed", "No hay fuentes instaladas"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    when {
                                        localMode && localRepos.isEmpty() -> t("Add an extension repository in Manga settings, then install sources from the Extensions tab.", "Añade un repositorio de extensiones en Ajustes de manga e instala fuentes desde la pestaña Extensiones.")
                                        localMode -> t("Install sources from your added repositories in the Extensions tab.", "Instala fuentes desde tus repositorios añadidos en la pestaña Extensiones.")
                                        else -> t("Install providers from your Suwayomi repository in the Extensions tab.", "Instala fuentes desde tu repositorio de Suwayomi en la pestaña Extensiones.")
                                    },
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Spacer(Modifier.height(14.dp))
                                if (localMode && localRepos.isEmpty()) {
                                    OutlinedButton(onClick = onSettings, shape = RoundedCornerShape(14.dp)) {
                                        Text(t("Open Manga settings", "Abrir ajustes de manga"))
                                    }
                                } else {
                                    OutlinedButton(onClick = { vm.requestBrowseSection(BrowseSection.EXTENSIONS) }, shape = RoundedCornerShape(14.dp)) {
                                        Text(t("Browse extensions", "Ver extensiones"))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            BrowseSection.EXTENSIONS -> {
                item(key = "ext-search", contentType = "search") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        SearchField(
                            state = extSearchState,
                            placeholder = if (localMode) t("Search extensions…", "Buscar extensiones…")
                            else t("Search providers from server repos…", "Buscar extensiones en los repositorios…"),
                        )
                    }
                }

                if (extLanguages.size > 2) {
                    item(key = "ext-langs", contentType = "langs") {
                        LazyRow(
                            modifier = Modifier.padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(extLanguages, key = { "extlang:$it" }) { lang ->
                                BrowseFilterPill(
                                    label = formatLanguageFilterLabel(lang, appLang),
                                    selected = extSelectedLang == lang,
                                    onClick = { extSelectedLang = lang },
                                )
                            }
                        }
                    }
                }

                if (extensionsError != null) {
                    item(key = "ext-err", contentType = "err") {
                        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(extensionsError.orEmpty(), Modifier.weight(1f), color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                            TextButton({ vm.loadExtensions(refreshOnline = true) }) { Text(t("Retry", "Reintentar")) }
                        }
                    }
                }

                if (filteredOutdated.isNotEmpty()) {
                    item(key = "ext-updates-header", contentType = "section") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                t("Updates available (${filteredOutdated.size})", "Actualizaciones disponibles (${filteredOutdated.size})"),
                                color = Ink.Warm,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                t("Update all", "Actualizar todas"),
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { vm.updateOutdatedExtensions(filteredOutdated.map { it.pkgName }) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    itemsIndexed(filteredOutdated, key = { _, it -> "ext-upd:${it.pkgName}" }, contentType = { _, _ -> "ext" }) { idx, ext ->
                        ExtensionRow(
                            ext = ext,
                            vm = vm,
                            busy = ext.pkgName in busyPkgs,
                            action = ExtensionAction.UPDATE,
                            shape = fusedBrowseShape(idx, filteredOutdated.lastIndex),
                            showDivider = idx < filteredOutdated.lastIndex,
                            onAction = { vm.updateExtension(ext) },
                            onSecondaryUninstall = { pendingUninstallExt = ext },
                        )
                    }
                }

                if (filteredInstalled.isNotEmpty()) {
                    item(key = "ext-installed-header", contentType = "section") {
                        Text(
                            t("Installed (${filteredInstalled.size})", "Instaladas (${filteredInstalled.size})"),
                            color = Ink.Accent,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(top = if (filteredOutdated.isNotEmpty()) 18.dp else 4.dp, bottom = 8.dp),
                        )
                    }
                    itemsIndexed(filteredInstalled, key = { _, it -> "ext-inst:${it.pkgName}" }, contentType = { _, _ -> "ext" }) { idx, ext ->
                        ExtensionRow(
                            ext = ext,
                            vm = vm,
                            busy = ext.pkgName in busyPkgs,
                            action = ExtensionAction.UNINSTALL,
                            shape = fusedBrowseShape(idx, filteredInstalled.lastIndex),
                            showDivider = idx < filteredInstalled.lastIndex,
                            onAction = { pendingUninstallExt = ext },
                        )
                    }
                }

                if (filteredAvailable.isNotEmpty()) {
                    item(key = "ext-avail-header", contentType = "section") {
                        Text(
                            if (localMode) t("Available (${filteredAvailable.size})", "Disponibles (${filteredAvailable.size})")
                            else t("Available in server repo (${filteredAvailable.size})", "Disponibles en el repositorio (${filteredAvailable.size})"),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(
                                top = if (filteredOutdated.isNotEmpty() || filteredInstalled.isNotEmpty()) 18.dp else 4.dp,
                                bottom = 8.dp,
                            ),
                        )
                    }
                    itemsIndexed(filteredAvailable, key = { _, it -> "ext-avail:${it.pkgName}" }, contentType = { _, _ -> "ext" }) { idx, ext ->
                        ExtensionRow(
                            ext = ext,
                            vm = vm,
                            busy = ext.pkgName in busyPkgs,
                            action = ExtensionAction.INSTALL,
                            shape = fusedBrowseShape(idx, filteredAvailable.lastIndex),
                            showDivider = idx < filteredAvailable.lastIndex,
                            onAction = { vm.installExtension(ext) },
                        )
                    }
                }

                if (!extensionsLoading && extensions.isEmpty() && extensionsError == null) {
                    item(key = "ext-empty", contentType = "empty") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(t("No extensions loaded", "No hay extensiones cargadas"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                if (localMode) {
                                    if (localRepos.isEmpty()) t("Add a Mihon extension repository in Manga settings to browse and install sources on this device.", "Añade un repositorio de extensiones Mihon en Ajustes de manga para explorar e instalar fuentes en este dispositivo.")
                                    else t("Pull down or tap refresh to fetch available extensions from your repositories.", "Desliza hacia abajo o pulsa actualizar para cargar las extensiones de tus repositorios.")
                                } else {
                                    t("Refresh to fetch available providers from your Suwayomi extension repositories.", "Actualiza para cargar las fuentes disponibles en tus repositorios de Suwayomi.")
                                },
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(14.dp))
                            if (localMode && localRepos.isEmpty()) {
                                OutlinedButton(onClick = onSettings, shape = RoundedCornerShape(14.dp)) {
                                    Text(t("Open Manga settings", "Abrir ajustes de manga"))
                                }
                            } else {
                                OutlinedButton(onClick = { vm.loadExtensions(refreshOnline = true) }, shape = RoundedCornerShape(14.dp)) {
                                    Text(if (localMode) t("Refresh extensions", "Actualizar extensiones") else t("Fetch from server repos", "Cargar desde repositorios"))
                                }
                            }
                        }
                    }
                }
            }

            BrowseSection.MIGRATE -> {
                item(key = "mig-search", contentType = "search") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        SearchField(
                            state = migrateSearchState,
                            placeholder = t("Search library providers or titles…", "Buscar fuentes o títulos de tu biblioteca…"),
                        )
                    }
                }

                if (migrateGroups.isEmpty()) {
                    item(key = "mig-empty", contentType = "empty") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (migrateSearchInput.isNotBlank()) t("No matching providers", "No hay fuentes que coincidan") else t("No library series", "No hay series en la biblioteca"),
                                style = MaterialTheme.typography.headlineMedium,
                                color = Ink.Text,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (migrateSearchInput.isNotBlank()) t("Try another provider name or series title.", "Prueba con otro nombre de fuente o título de serie.")
                                else if (localMode) t("Series in your local library will appear here grouped by source.", "Las series de tu biblioteca local aparecerán aquí agrupadas por fuente.")
                                else t("Series in your Suwayomi library will appear here grouped by provider.", "Las series de tu biblioteca de Suwayomi aparecerán aquí agrupadas por fuente."),
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                } else {
                    item(key = "mig-header", contentType = "section") {
                        Text(
                            t("Library providers (${migrateGroups.size})", "Fuentes en biblioteca (${migrateGroups.size})"),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                        )
                    }
                    itemsIndexed(migrateGroups, key = { _, it -> "mig-src:${it.first}" }, contentType = { _, _ -> "mig-src" }) { groupIdx, (sourceKey, meta, list) ->
                        val (sourceName, isMissing) = meta
                        val expanded = expandedMigrateSource == sourceKey || migrateSearchInput.isNotBlank()
                        val shape = fusedBrowseShape(groupIdx, migrateGroups.lastIndex)
                        BrowseEntryRow(
                            icon = Symbols.Migrate,
                            iconTint = if (isMissing) Ink.Error else Ink.Accent,
                            title = sourceName,
                            titleBadge = if (isMissing) t("Unavailable", "No disponible") else null,
                            subtitle = t("${list.size} series in library", "${list.size} series en la biblioteca"),
                            shape = shape,
                            showDivider = groupIdx < migrateGroups.lastIndex,
                            onClick = { expandedMigrateSource = if (expandedMigrateSource == sourceKey) null else sourceKey },
                            trailing = {
                                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Icon(if (expanded) Symbols.Up else Symbols.Down, null, Modifier.size(19.dp), tint = Ink.Muted)
                                }
                            },
                            expandedContent = if (expanded) {
                                {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 14.dp),
                                        thickness = .5.dp,
                                        color = Ink.Line.copy(alpha = .4f),
                                    )
                                    list.forEachIndexed { idx, series ->
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable { vm.startMigration(series.id) }
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(36.dp).height(52.dp))
                                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                                Text(series.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    t("${series.totalChapters} chapters · ${series.unreadCount} unread", "${series.totalChapters} capítulos · ${series.unreadCount} sin leer"),
                                                    color = Ink.Muted,
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                            Text(t("Migrate", "Migrar"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                                        }
                                        if (idx < list.lastIndex) {
                                            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Ink.Line.copy(alpha = .35f), thickness = .5.dp)
                                        }
                                    }
                                }
                            } else null,
                        )
                    }
                    item(key = "mig-hint", contentType = "section") {
                        Text(
                            t(
                                "Pick a provider to move series to another source while keeping your reading progress and shelves.",
                                "Elige una fuente para mover series a otra conservando tu progreso de lectura y tus estanterías.",
                            ),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
        }
    }
    }

    val extToUninstall = pendingUninstallExt
    if (extToUninstall != null) {
        AlertDialog(
            onDismissRequest = { pendingUninstallExt = null },
            title = { Text(t("Uninstall ${extToUninstall.name}?", "¿Desinstalar ${extToUninstall.name}?")) },
            text = {
                Text(
                    if (localMode) t(
                        "This removes the extension from this device. Existing series stay in your library until migrated.",
                        "Esto elimina la extensión de este dispositivo. Las series existentes permanecerán en tu biblioteca hasta que las migres.",
                    ) else t(
                        "This removes the extension from your Suwayomi server. Existing series stay in your library until migrated.",
                        "Esto elimina la extensión de tu servidor Suwayomi. Las series existentes permanecerán en tu biblioteca hasta que las migres.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    pendingUninstallExt = null
                    vm.uninstallExtension(extToUninstall)
                }) { Text(t("Uninstall", "Desinstalar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingUninstallExt = null }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
fun AddExtensionRepoDialog(
    busy: Boolean,
    error: String?,
    onClearError: () -> Unit,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var urlInput by remember { mutableStateOf("") }
    val submit = {
        if (!busy && urlInput.isNotBlank()) onAdd(urlInput)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Add extension repository", "Añadir repositorio de extensiones")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    t(
                        "Enter a Mihon or Tachiyomi repository URL (index.pb, index.min.json, or tachiyomi://add-repo link).",
                        "Introduce la URL de un repositorio de Mihon o Tachiyomi (index.pb, index.min.json o enlace tachiyomi://add-repo).",
                    ),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        if (error != null) onClearError()
                    },
                    label = { Text(t("Repository URL", "URL del repositorio")) },
                    placeholder = { Text("https://…/index.pb", color = Ink.Muted.copy(alpha = .6f)) },
                    singleLine = true,
                    enabled = !busy,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                if (error != null) {
                    Text(error, color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = submit,
                enabled = !busy && urlInput.isNotBlank(),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                } else {
                    Text(t("Add", "Añadir"))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(t("Cancel", "Cancelar"))
            }
        },
        containerColor = Ink.Surface,
    )
}

@Composable
fun LocalExtensionReposSheet(
    vm: MangaViewModel,
    dismiss: () -> Unit,
) {
    val repos by vm.localRepos.collectAsStateWithLifecycle()
    val repoBusy by vm.repoBusy.collectAsStateWithLifecycle()
    val repoError by vm.repoError.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<LocalExtensionRepo?>(null) }

    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(t("Extension repositories", "Repositorios de extensiones"), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                t(
                    "Sources installed from these repositories run natively on this device.",
                    "Las fuentes instaladas desde estos repositorios se ejecutan de forma nativa en este dispositivo.",
                ),
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            ActionRow(
                label = t("Add repository", "Añadir repositorio"),
                icon = Symbols.Add,
                subtitle = t("Supports index.pb and index.min.json feeds", "Compatible con index.pb e index.min.json"),
            ) {
                vm.clearRepoError()
                showAddDialog = true
            }
            if (repos.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(repos, key = { it.url }) { repo ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(repo.name, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    t("${repo.extensionCount} extensions · ${repo.url}", "${repo.extensionCount} extensiones · ${repo.url}"),
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton({ pendingRemove = repo }) {
                                Icon(Symbols.Delete, t("Remove repository", "Eliminar repositorio"), Modifier.size(19.dp), tint = Ink.Muted)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddExtensionRepoDialog(
            busy = repoBusy,
            error = repoError,
            onClearError = vm::clearRepoError,
            onAdd = { url ->
                vm.addLocalExtensionRepo(url) { showAddDialog = false }
            },
            onDismiss = {
                if (!repoBusy) {
                    vm.clearRepoError()
                    showAddDialog = false
                }
            },
        )
    }

    val repoToRemove = pendingRemove
    if (repoToRemove != null) {
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(t("Remove ${repoToRemove.name}?", "¿Eliminar ${repoToRemove.name}?")) },
            text = {
                Text(
                    t(
                        "Installed extensions stay available until uninstalled, but will no longer update from this repository.",
                        "Las extensiones instaladas seguirán disponibles hasta que las desinstales, pero dejarán de actualizarse desde este repositorio.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    pendingRemove = null
                    vm.removeLocalExtensionRepo(repoToRemove.url)
                }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingRemove = null }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}

private fun fusedBrowseShape(index: Int, lastIndex: Int): Shape = when {
    index == 0 && index == lastIndex -> RoundedCornerShape(14.dp)
    index == 0 -> RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    index == lastIndex -> RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)
    else -> RectangleShape
}

private enum class ExtensionAction { INSTALL, UNINSTALL, UPDATE }

@Composable
private fun BrowseFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) Ink.Accent.copy(alpha = .16f) else Ink.Surface.copy(alpha = .75f),
        border = BorderStroke(.5.dp, if (selected) Ink.Accent.copy(alpha = .45f) else Ink.Line.copy(alpha = .45f)),
        modifier = Modifier.semantics { this.selected = selected },
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            color = if (selected) Ink.Accent else Ink.Muted,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BrowseEntryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    leading: (@Composable () -> Unit)? = null,
    title: String,
    titleBadge: String? = null,
    subtitle: String? = null,
    shape: Shape,
    showDivider: Boolean,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
    expandedContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Surface),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .heightIn(min = 64.dp)
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) leading() else Icon(icon, null, Modifier.size(20.dp), tint = iconTint)
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        title,
                        color = Ink.Text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!titleBadge.isNullOrBlank()) {
                        Text(titleBadge, color = Ink.Error, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            trailing()
        }
        expandedContent?.invoke(this)
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = .5.dp,
                color = Ink.Line.copy(alpha = .4f),
            )
        }
    }
}

@Composable
private fun ExtensionRow(
    ext: RemoteMangaExtension,
    vm: MangaViewModel,
    busy: Boolean,
    action: ExtensionAction,
    shape: Shape,
    showDivider: Boolean,
    onAction: () -> Unit,
    onSecondaryUninstall: (() -> Unit)? = null,
) {
    val meta = buildList {
        if (ext.lang.isNotBlank()) add(ext.lang.uppercase())
        if (ext.versionName.isNotBlank()) add("v${ext.versionName}")
        if (ext.isNsfw) add("18+")
        if (ext.repo.isNotBlank()) add(ext.repo.substringAfter("://").substringBefore('/'))
    }.joinToString(" · ")
    BrowseEntryRow(
        icon = Symbols.Extensions,
        iconTint = if (ext.hasUpdate) Ink.Warm else Ink.Accent,
        leading = {
            RemoteSourceIcon(
                keyId = "ext:${ext.pkgName}",
                iconUrl = ext.iconUrl,
                fallback = Symbols.Extensions,
                tint = if (ext.hasUpdate) Ink.Warm else Ink.Accent,
                vm = vm,
            )
        },
        title = ext.name,
        titleBadge = if (ext.isObsolete) t("Obsolete", "Obsoleta") else null,
        subtitle = meta.ifBlank { null },
        shape = shape,
        showDivider = showDivider,
        trailing = {
            if (busy) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Ink.Accent, strokeWidth = 2.dp)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (icon, description, tint) = when (action) {
                        ExtensionAction.INSTALL -> Triple(Symbols.Download, t("Install ${ext.name}", "Instalar ${ext.name}"), Ink.Accent)
                        ExtensionAction.UNINSTALL -> Triple(Symbols.Delete, t("Uninstall ${ext.name}", "Desinstalar ${ext.name}"), Ink.Muted)
                        ExtensionAction.UPDATE -> Triple(Symbols.Refresh, t("Update ${ext.name}", "Actualizar ${ext.name}"), Ink.Warm)
                    }
                    IconButton(onClick = onAction) {
                        Icon(icon, description, Modifier.size(20.dp), tint = tint)
                    }
                    if (onSecondaryUninstall != null) {
                        IconButton(onClick = onSecondaryUninstall) {
                            Icon(Symbols.Delete, t("Uninstall ${ext.name}", "Desinstalar ${ext.name}"), Modifier.size(19.dp), tint = Ink.Muted)
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun SourceRow(
    source: RemoteMangaSource,
    vm: MangaViewModel,
    pinned: Boolean,
    shape: Shape,
    showDivider: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    val subtitle = buildList {
        add(source.lang.uppercase())
        if (source.supportsLatest) add(tr("Popular & Latest", "Populares y recientes", lang)) else add(tr("Popular", "Populares", lang))
    }.joinToString(" · ")
    BrowseEntryRow(
        icon = Symbols.Browse,
        iconTint = Ink.Accent,
        leading = {
            RemoteSourceIcon(
                keyId = "src:${source.id}",
                iconUrl = source.iconUrl,
                fallback = Symbols.Browse,
                tint = Ink.Accent,
                vm = vm,
            )
        },
        title = source.displayName,
        subtitle = subtitle,
        shape = shape,
        showDivider = showDivider,
        onClick = onOpen,
        trailing = {
            IconButton(onPin) {
                Icon(Symbols.Pin, if (pinned) t("Unpin source", "Desfijar fuente") else t("Pin source", "Fijar fuente"), Modifier.size(19.dp), tint = if (pinned) Ink.Warm else Ink.Muted)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceBrowseScreen(
    state: SourceBrowseState,
    vm: MangaViewModel,
    onBack: () -> Unit,
    onSelectManga: (RemoteMangaSeries) -> Unit,
) {
    val searchState = key(state.source.id) { rememberTextFieldState(initialText = state.query) }
    val searchText = searchState.text.toString()
    val focusManager = LocalFocusManager.current
    var lastBrowseMode by rememberSaveable(state.source.id) { mutableStateOf(SourceFetchType.POPULAR) }
    val gridState = rememberLazyGridState()
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = state.loading && state.page == 1,
        isRefreshingNow = { vm.sourceBrowse.value?.let { it.loading && it.page == 1 } == true },
    )

    LaunchedEffect(gridState, state.items.size, state.hasNextPage, state.loading) {
        snapshotFlow {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (lastVisible, total) ->
                if (state.hasNextPage && !state.loading && total > 0 && lastVisible >= total - 6) {
                    vm.loadMoreSourcePage()
                }
            }
    }

    PredictiveBackContainer(onBack = onBack) {
    Surface(Modifier.fillMaxSize(), color = Ink.Background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text) }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(state.source.displayName, style = MaterialTheme.typography.titleLarge, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.source.lang.uppercase(), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                }
            }

            val sourceModeTabs = buildList {
                add(EditorialTab(SourceFetchType.POPULAR.name, t("Popular", "Populares")))
                if (state.source.supportsLatest) {
                    add(EditorialTab(SourceFetchType.LATEST.name, t("Latest", "Recientes")))
                }
                add(EditorialTab(SourceFetchType.SEARCH.name, t("Search", "Buscar")))
            }
            EditorialScrollableTabBar(
                tabs = sourceModeTabs,
                selectedKey = state.mode.name,
                onSelect = { key ->
                    when (key) {
                        SourceFetchType.POPULAR.name -> {
                            lastBrowseMode = SourceFetchType.POPULAR
                            vm.switchSourceMode(SourceFetchType.POPULAR)
                        }
                        SourceFetchType.LATEST.name -> {
                            lastBrowseMode = SourceFetchType.LATEST
                            vm.switchSourceMode(SourceFetchType.LATEST)
                        }
                        SourceFetchType.SEARCH.name -> {
                            if (searchText.isNotBlank()) vm.switchSourceMode(SourceFetchType.SEARCH, searchText)
                        }
                    }
                },
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            Spacer(Modifier.height(12.dp))
            Box(Modifier.padding(horizontal = 20.dp)) {
                SearchField(
                    state = searchState,
                    placeholder = t("Search ${state.source.displayName}…", "Buscar en ${state.source.displayName}…"),
                    onSearch = {
                        focusManager.clearFocus()
                        val q = searchState.text.toString()
                        if (q.isNotBlank()) vm.switchSourceMode(SourceFetchType.SEARCH, q)
                    },
                    onClear = { vm.switchSourceMode(lastBrowseMode) },
                )
            }

            Spacer(Modifier.height(12.dp))
            PullToRefreshBox(
                isRefreshing = state.loading && state.page == 1,
                onRefresh = { vm.switchSourceMode(state.mode, state.query) },
                state = pullState,
                modifier = Modifier.fillMaxSize(),
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = state.loading && state.page == 1,
                        modifier = Modifier.align(Alignment.TopCenter),
                        containerColor = Ink.Raised,
                        color = Ink.Accent,
                    )
                },
            ) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    if (state.error != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(state.error, color = Ink.Error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton({ vm.switchSourceMode(state.mode, state.query) }) { Text(t("Retry", "Reintentar")) }
                            }
                        }
                    }
                    if (!state.loading && state.items.isEmpty() && state.error == null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(t("No titles found", "No se han encontrado títulos"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    if (state.mode == SourceFetchType.SEARCH) t("Try a different search query.", "Prueba con otra búsqueda.") else t("Pull down to refresh this source.", "Desliza hacia abajo para actualizar esta fuente."),
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    items(state.items, key = { "${state.source.id}:${it.remoteId}" }) { manga ->
                        Column(Modifier.clickable { onSelectManga(manga) }) {
                            Box {
                                BrowseRemoteCover(manga, vm, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                if (manga.inLibrary) {
                                    CoverCornerTag(
                                        shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                                        modifier = Modifier.align(Alignment.TopStart),
                                    ) {
                                        Text(t("In library", "En biblioteca"), color = Ink.Accent, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                                    Text(t("Load more", "Cargar más"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MangaDownloadsTab(
    vm: MangaViewModel,
    downloads: List<MangaChapterWithSeries>,
    downloadProgress: Map<String, MangaDownloadProgress>,
    serverDownloadStatus: SuwayomiServerDownloadStatus,
    localMode: Boolean,
    incognito: Boolean,
    insets: PaddingValues,
    onOpenServerQueue: () -> Unit,
    onSwitchMode: (AppMode) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val searchState = rememberTextFieldState()
    val searchQuery = searchState.text.toString()
    val activeQueue = remember(downloads) { downloads.filter { it.chapter.isDownloadActive || it.chapter.localState == MangaChapterEntity.FAILED } }
    val readyChapters = remember(downloads) { downloads.filter { it.chapter.localState == MangaChapterEntity.READY } }
    val readyBySeries = remember(readyChapters, searchQuery) {
        val needle = SearchQuery(searchQuery)
        readyChapters.groupBy { it.series }.entries
            .filter { it.key != null }
            .map { (series, list) -> series!! to list }
            .filter { (series, _) -> needle.matches(series.searchText.ifBlank { normalizeSearch(series.title) }) }
            .sortedBy { normalizeSearch(it.first.title) }
    }
    val totalBytes = remember(readyChapters) { readyChapters.sumOf { it.chapter.localBytes.coerceAtLeast(0L) } }

    LazyVerticalGrid(
        columns = GridCells.Adaptive((108 * density.fontScale.coerceIn(1f, 1.65f)).dp),
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = insets.calculateTopPadding() + 14.dp,
            bottom = insets.calculateBottomPadding() + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            Column(Modifier.fillMaxWidth()) {
                val hasServerActivity = !localMode && (serverDownloadStatus.isRunning || serverDownloadStatus.queue.isNotEmpty())
                MangaTabHeader(
                    title = t("Downloaded", "Descargados"),
                    localMode = localMode,
                    incognito = incognito,
                    onSwitchMode = onSwitchMode,
                    onSettings = onSettings,
                    leadingActions = if (!localMode) {
                        {
                            IconButton(onClick = onOpenServerQueue) {
                                Box {
                                    Icon(
                                        Symbols.Server,
                                        t("Suwayomi server queue", "Cola del servidor Suwayomi"),
                                        tint = if (hasServerActivity) Ink.Accent else Ink.Text,
                                        modifier = Modifier.size(21.dp),
                                    )
                                    if (hasServerActivity) {
                                        Box(
                                            Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(x = 3.dp, y = (-2).dp)
                                                .size(7.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(if (serverDownloadStatus.isRunning) Ink.Accent else Ink.Warm),
                                        )
                                    }
                                }
                            }
                        }
                    } else null,
                )
                Spacer(Modifier.height(16.dp))
                SearchField(
                    state = searchState,
                    placeholder = t("Search your downloads", "Buscar en tus descargas"),
                )
                if (hasServerActivity) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenServerQueue)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .width(2.5.dp)
                                .height(30.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (serverDownloadStatus.isRunning) Ink.Accent else Ink.Warm),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t("Suwayomi server queue", "Cola del servidor Suwayomi"), color = Ink.Text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            val queueSub = when {
                                serverDownloadStatus.queue.isNotEmpty() ->
                                    t(
                                        "${serverDownloadStatus.queue.size} queued · ${if (serverDownloadStatus.isRunning) "Running" else "Paused"}",
                                        "${serverDownloadStatus.queue.size} en cola · ${if (serverDownloadStatus.isRunning) "En ejecución" else "En pausa"}",
                                    )
                                else -> t("Downloader active", "Descargador activo")
                            }
                            Text(queueSub, color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(
                            t("Manage", "Gestionar"),
                            color = Ink.Accent,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        if (activeQueue.isNotEmpty()) {
            item(key = "queue", span = { GridItemSpan(maxLineSpan) }, contentType = "queue") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(t("In progress", "En curso"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        if (activeQueue.any { it.chapter.isDownloadActive }) {
                            TextButton(
                                onClick = vm::cancelAllDownloads,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(t("Cancel all", "Cancelar todo"), color = Ink.Error, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    activeQueue.forEachIndexed { idx, entry ->
                        val ch = entry.chapter
                        val series = entry.series
                        val prog = downloadProgress[ch.id]
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(series?.title ?: "Manga", color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        when {
                                            ch.localState == MangaChapterEntity.FAILED -> t("${ch.name} · Failed", "${ch.name} · Error")
                                            prog != null && prog.totalPages > 0 -> t("${ch.name} · ${prog.completedPages}/${prog.totalPages} pages", "${ch.name} · ${prog.completedPages}/${prog.totalPages} páginas")
                                            ch.localState == MangaChapterEntity.RUNNING -> t("${ch.name} · Downloading…", "${ch.name} · Descargando…")
                                            else -> t("${ch.name} · Queued", "${ch.name} · En cola")
                                        },
                                        color = if (ch.localState == MangaChapterEntity.FAILED) Ink.Error else Ink.Muted,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (ch.localState == MangaChapterEntity.FAILED) {
                                    TextButton({ vm.downloadChapter(ch.id) }) { Text(t("Retry", "Reintentar")) }
                                }
                                IconButton({ vm.cancelChapterDownload(ch.id) }) {
                                    Icon(Symbols.Close, t("Cancel download", "Cancelar descarga"), Modifier.size(18.dp), tint = Ink.Muted)
                                }
                            }
                            if (ch.isDownloadActive) {
                                if (prog != null && prog.totalPages > 0) {
                                    LinearProgressIndicator(
                                        progress = { (prog.completedPages.toFloat() / prog.totalPages).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(2.dp),
                                        color = Ink.Accent,
                                        trackColor = Ink.Line.copy(alpha = .5f),
                                        drawStopIndicator = {},
                                    )
                                } else {
                                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Ink.Accent, trackColor = Ink.Line.copy(alpha = .5f))
                                }
                            }
                        }
                        if (idx < activeQueue.lastIndex) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                        }
                    }
                }
            }
        }

        item(key = "count", span = { GridItemSpan(maxLineSpan) }, contentType = "count") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (searchQuery.isNotBlank()) t("Search results", "Resultados de búsqueda") else t("On this device", "En este dispositivo"),
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.Text,
                )
                Spacer(Modifier.weight(1f))
                val summary = if (readyChapters.isNotEmpty()) {
                    "${readyBySeries.size} · ${formatBytes(totalBytes)}"
                } else {
                    readyBySeries.size.toString()
                }
                Text(summary, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (readyBySeries.isEmpty() && activeQueue.isEmpty()) {
            item(key = "empty-dl", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (searchQuery.isNotBlank()) t("No downloads found", "No se han encontrado descargas") else t("Ready when you are", "Listo cuando quieras"),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Ink.Text,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (searchQuery.isNotBlank()) t("Try another title or author.", "Prueba con otro título o autor.")
                        else t("Download chapters from any series to read offline.", "Descarga capítulos de cualquier serie para leerlos sin conexión."),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        items(readyBySeries, key = { "dl-series:${it.first.id}" }, contentType = { "series-dl" }) { (series, chList) ->
            val bytes = chList.sumOf { it.chapter.localBytes.coerceAtLeast(0L) }
            Column(
                Modifier.combinedClickable(
                    onClick = { vm.openSeriesDetail(series.id) },
                    onLongClick = { vm.resumeSeries(series.id) },
                    onLongClickLabel = t("Resume series", "Continuar serie"),
                ),
            ) {
                Box {
                    MangaCover(series.id, series.title, series.coverPath, context, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                    CoverCornerTag(
                        shape = RoundedCornerShape(topEnd = 6.dp, bottomStart = 6.dp),
                        modifier = Modifier.align(Alignment.TopEnd),
                    ) {
                        Icon(Symbols.Downloaded, null, Modifier.size(13.dp), tint = Ink.Accent)
                    }
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    series.title,
                    color = Ink.Text,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    t("${chList.size} ch · ${formatBytes(bytes)}", "${chList.size} cap. · ${formatBytes(bytes)}"),
                    Modifier.padding(top = 3.dp),
                    color = Ink.Muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
    var confirmDelete by remember(chapter.id) { mutableStateOf(false) }
    when (chapter.localState) {
        MangaChapterEntity.READY -> IconButton({ confirmDelete = true }, modifier = Modifier.size(44.dp)) {
            Icon(Symbols.Downloaded, t("Remove offline chapter", "Eliminar capítulo sin conexión"), Modifier.size(18.dp), tint = Ink.Accent)
        }
        MangaChapterEntity.RUNNING, MangaChapterEntity.QUEUED -> IconButton(onCancel, modifier = Modifier.size(44.dp)) {
            if (progress != null && progress.totalPages > 0) {
                CircularProgressIndicator(
                    progress = { (progress.completedPages.toFloat() / progress.totalPages).coerceIn(0f, 1f) },
                    modifier = Modifier.size(18.dp),
                    color = Ink.Warm,
                    trackColor = Ink.Line,
                    strokeWidth = 1.8.dp,
                )
            } else {
                CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Warm, strokeWidth = 1.8.dp)
            }
        }
        MangaChapterEntity.FAILED -> IconButton(onDownload, modifier = Modifier.size(44.dp)) {
            Icon(Symbols.Refresh, t("Retry download", "Reintentar descarga"), Modifier.size(18.dp), tint = Ink.Error)
        }
        else -> IconButton(onDownload, modifier = Modifier.size(44.dp)) {
            Icon(Symbols.Download, t("Download chapter", "Descargar capítulo"), Modifier.size(18.dp), tint = Ink.Muted)
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(t("Remove offline chapter?", "¿Eliminar el capítulo sin conexión?")) },
            text = {
                Text(
                    t(
                        "Remove the downloaded pages for \"${chapter.name}\" from this device? Your reading progress will be kept.",
                        "¿Eliminar las páginas descargadas de \"${chapter.name}\" de este dispositivo? Se conservará tu progreso de lectura.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    onDelete()
                }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
private fun MangaBottomTabs(
    selected: MangaDestination,
    activeDownloads: Int,
    localMode: Boolean,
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
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            if (dest == MangaDestination.LIBRARY) {
                                MangaModeIcon(
                                    localMode = localMode,
                                    tint = if (active) Ink.Accent else Ink.Muted,
                                    size = 22.dp,
                                    badgeRingColor = Ink.Background,
                                )
                            } else {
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
                            }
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
                        Text(dest.localizedLabel(), color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
