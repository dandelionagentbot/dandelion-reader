package app.dandelion.reader.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import java.io.File
import java.util.Locale

data class DesktopGlobalSearchSourceResult(
    val source: RemoteMangaSource,
    val loading: Boolean = false,
    val items: List<RemoteMangaSeries> = emptyList(),
    val error: String? = null,
)

data class DesktopSourceBrowseState(
    val source: RemoteMangaSource,
    val mode: SourceFetchType = SourceFetchType.POPULAR,
    val query: String = "",
    val page: Int = 1,
    val hasNextPage: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val items: List<RemoteMangaSeries> = emptyList(),
)

private const val DESKTOP_ALL_LANGUAGES = "__all__"

private fun formatDesktopLanguageLabel(lang: String, appLang: AppLanguage): String = when (lang) {
    DESKTOP_ALL_LANGUAGES -> tr("All languages", "Todos los idiomas", appLang)
    "all" -> "MULTI"
    "localsourcelang" -> "LOCAL"
    else -> lang.uppercase(Locale.ROOT)
}

private fun fusedDesktopBrowseShape(index: Int, lastIndex: Int): Shape = when {
    index == 0 && index == lastIndex -> RoundedCornerShape(12.dp)
    index == 0 -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    index == lastIndex -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
    else -> RectangleShape
}

@Composable
fun DesktopMangaWorkspace(
    destination: DesktopDestination,
    connected: Boolean,
    localMode: Boolean = true,
    categories: List<MangaCategoryEntity>,
    library: List<MangaSeriesWithCategories>,
    updates: List<MangaChapterWithSeries>,
    filter: MangaLibraryFilter,
    preferences: DesktopAppPreferences,
    syncing: Boolean,
    syncError: String?,
    syncMessage: String? = null,
    localComicFolders: List<LocalFolderEntity> = emptyList(),
    localUpdateStatus: SuwayomiLibraryUpdateStatus = SuwayomiLibraryUpdateStatus(),
    selectedSeriesId: String?,
    selectedSeries: MangaSeriesEntity?,
    selectedChapters: List<MangaChapterEntity>,
    sources: List<RemoteMangaSource>,
    extensions: List<RemoteMangaExtension>,
    extensionBusyPkgs: Set<String> = emptySet(),
    hasLocalRepos: Boolean = false,
    globalSearchQuery: String,
    globalSearchActive: Boolean,
    globalSearchResults: List<DesktopGlobalSearchSourceResult>,
    sourceBrowse: DesktopSourceBrowseState?,
    showFilterInspector: Boolean,
    downloadsDirLabel: String,
    onDismissSyncMessage: () -> Unit = {},
    onImportLocalComic: () -> Unit = {},
    onAddComicFolder: () -> Unit = {},
    onRemoveLocalComicSeries: (MangaSeriesEntity) -> Unit = {},
    onFilterChange: (MangaLibraryFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onSelectSeries: (String?) -> Unit,
    onCloseFilterInspector: () -> Unit,
    onOpenChapter: (MangaSeriesEntity, MangaChapterEntity, List<MangaChapterEntity>) -> Unit,
    onDownloadChapter: (MangaSeriesEntity, MangaChapterEntity) -> Unit,
    onMarkChapterRead: (MangaChapterEntity, Boolean) -> Unit,
    onToggleChapterBookmark: (MangaChapterEntity) -> Unit,
    onSetSeriesReaderMode: (String, MangaReaderMode?) -> Unit,
    onRefreshSeriesChapters: (MangaSeriesEntity) -> Unit,
    onToggleSeriesInLibrary: (MangaSeriesEntity) -> Unit,
    onAssignSeriesCategories: (MangaSeriesEntity, Set<Int>) -> Unit = { _, _ -> },
    onRefreshLibrary: () -> Unit = {},
    onOpenBrowseExtensions: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRefreshExtensions: () -> Unit = {},
    onRunGlobalSearch: (String) -> Unit,
    onClearGlobalSearch: () -> Unit,
    onOpenSource: (RemoteMangaSource, String?) -> Unit,
    onCloseSource: () -> Unit,
    onSwitchSourceMode: (SourceFetchType, String) -> Unit,
    onLoadMoreSourcePage: () -> Unit,
    onTogglePinSource: (String) -> Unit,
    onOpenRemoteSeries: (RemoteMangaSeries) -> Unit,
    onExtensionAction: (String, Boolean?, Boolean?, Boolean?) -> Unit,
    onOpenServers: () -> Unit,
    initialBrowseSection: String = "sources",
    serverDownloadStatus: SuwayomiServerDownloadStatus = SuwayomiServerDownloadStatus(),
    serverQueuePanelOpen: Boolean = false,
    onToggleServerQueuePanel: (() -> Unit)? = null,
    onRefreshServerQueue: (() -> Unit)? = null,
    onControlServerQueue: ((Boolean?) -> Unit)? = null,
    onDequeueServerChapter: ((Int) -> Unit)? = null,
) {
    val visibleCategories = remember(categories) { categories.filterNot { it.hidden } }
    val visibleLibrary = remember(library, filter) { filterAndSortMangaLibrary(library, filter) }
    val libraryRemoteIds = remember(library) { library.mapTo(HashSet()) { it.series.remoteId } }
    val activeSelectedSeries = selectedSeries ?: library.firstOrNull { it.series.id == selectedSeriesId }?.series
    val activeSelectedCategoryIds = remember(library, activeSelectedSeries?.id) {
        library.firstOrNull { it.series.id == activeSelectedSeries?.id }?.categoryIds.orEmpty()
    }

    if (!localMode && !connected && library.isEmpty() && localComicFolders.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().background(Ink.Background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopMangaModeIcon(localMode = false, tint = Ink.Muted.copy(alpha = 0.65f), size = 42.dp, badgeRingColor = Ink.Background)
                Text(t("Connect Suwayomi-Server", "Conectar Suwayomi-Server"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                Text(
                    t(
                        "Sync shelves, manga/manhwa/manhua libraries, chapters, extensions, or read local CBZ, CBR, PDF & EPUB comics.",
                        "Sincroniza estanterías, bibliotecas de manga, manhwa y manhua, capítulos, extensiones o lee cómics locales CBZ, CBR, PDF y EPUB.",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Muted,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onOpenServers,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    ) {
                        Text(t("Connect server", "Conectar servidor"))
                    }
                    OutlinedButton(
                        onClick = { onUpdatePreferences { it.copy(mangaLocalMode = true, mangaSelectedCategoryId = null) } },
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(t("Use local mode", "Usar modo local"), color = Ink.Accent)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = onImportLocalComic) {
                        Icon(Symbols.File, null, Modifier.size(15.dp), tint = Ink.Accent)
                        Spacer(Modifier.width(6.dp))
                        Text(t("Import comic", "Importar cómic"), color = Ink.Accent)
                    }
                    TextButton(onClick = onAddComicFolder) {
                        Icon(Symbols.FolderAdd, null, Modifier.size(15.dp), tint = Ink.Accent)
                        Spacer(Modifier.width(6.dp))
                        Text(t("Add comic folder", "Añadir carpeta"), color = Ink.Accent)
                    }
                }
            }
        }
        return
    }

    val lang = LocalAppLanguage.current
    var browseSection by remember(initialBrowseSection) { mutableStateOf(initialBrowseSection) }
    var searchInput by remember { mutableStateOf(globalSearchQuery) }
    var selectedLang by remember { mutableStateOf(DESKTOP_ALL_LANGUAGES) }

    LaunchedEffect(globalSearchQuery, globalSearchActive) {
        if (globalSearchActive && globalSearchQuery.isNotBlank() && searchInput != globalSearchQuery) {
            searchInput = globalSearchQuery
        }
    }

    val headerTitle = when (destination) {
        DesktopDestination.MANGA_LIBRARY -> t("Library", "Biblioteca")
        DesktopDestination.MANGA_UPDATES -> t("Updates", "Novedades")
        DesktopDestination.MANGA_BROWSE -> t("Browse", "Explorar")
        DesktopDestination.MANGA_DOWNLOADED -> t("Downloaded", "Descargados")
        else -> t("Manga", "Manga")
    }

    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        // Fixed full-width top header — opening/closing right inspectors never shifts the title, search bar, or tabs
        DesktopWorkspaceHeader(
            title = headerTitle,
            leadingContent = when {
                destination == DesktopDestination.MANGA_LIBRARY && (preferences.mangaIncognito || syncing) -> {
                    {
                        if (preferences.mangaIncognito) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Symbols.Incognito, null, tint = Ink.Warm, modifier = Modifier.size(14.dp))
                                Text(t("Incognito", "Incógnito"), style = MaterialTheme.typography.labelMedium, color = Ink.Warm)
                            }
                        }
                        if (syncing) {
                            CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Accent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                destination == DesktopDestination.MANGA_DOWNLOADED && !localMode && onToggleServerQueuePanel != null -> {
                    {
                        val hasServerActivity = serverDownloadStatus.isRunning || serverDownloadStatus.queue.isNotEmpty()
                        IconButton(onClick = onToggleServerQueuePanel, modifier = Modifier.size(34.dp)) {
                            Box {
                                Icon(
                                    Symbols.Server,
                                    t("Suwayomi server queue", "Cola del servidor Suwayomi"),
                                    tint = when {
                                        serverQueuePanelOpen || hasServerActivity -> Ink.Accent
                                        else -> Ink.Muted
                                    },
                                    modifier = Modifier.size(19.dp),
                                )
                                if (hasServerActivity) {
                                    Box(
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .offset(x = 3.dp, y = (-2).dp)
                                            .size(7.dp)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(if (serverDownloadStatus.isRunning) Ink.Accent else Ink.Warm),
                                    )
                                }
                            }
                        }
                    }
                }
                else -> null
            },
            trailingContent = when (destination) {
                DesktopDestination.MANGA_LIBRARY -> {
                    {
                        DesktopSearchBar(
                            value = filter.query,
                            onValueChange = { onFilterChange(filter.copy(query = it)) },
                            placeholder = t("Search your library", "Busca en tu biblioteca"),
                            modifier = Modifier.width(360.dp),
                        )
                    }
                }
                DesktopDestination.MANGA_BROWSE -> {
                    {
                        val outdatedCount = extensions.count { it.isInstalled && it.hasUpdate }
                        val warmColor = Ink.Warm
                        DesktopUnderlineTabBar(
                            tabs = listOf(
                                DesktopUnderlineTab("sources", tr("Sources", "Fuentes", lang)),
                                DesktopUnderlineTab(
                                    "extensions",
                                    tr("Extensions", "Extensiones", lang),
                                    count = outdatedCount.takeIf { it > 0 },
                                    countTint = warmColor.takeIf { outdatedCount > 0 },
                                ),
                                DesktopUnderlineTab("migrate", tr("Migrate", "Migrar", lang)),
                            ),
                            selectedKey = browseSection,
                            onSelect = { browseSection = it },
                            showDivider = false,
                        )
                    }
                }
                else -> null
            },
        )

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 16.dp)) {
                when (destination) {
                    DesktopDestination.MANGA_LIBRARY -> {
                        // Clean flat underline tab strip for Shelves (no outlined FilterChip pills!)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                        if (preferences.mangaShowAllShelf) {
                            ShelfTabItem(
                                label = t("All", "Todos"),
                                count = library.size,
                                selected = filter.categoryId == null,
                                onClick = {
                                    onFilterChange(filter.copy(categoryId = null))
                                    onUpdatePreferences { it.copy(mangaSelectedCategoryId = null) }
                                },
                            )
                        }
                        visibleCategories.forEach { cat ->
                            val count = library.count { cat.id in it.categoryIds }
                            ShelfTabItem(
                                label = cat.name,
                                count = count,
                                selected = filter.categoryId == cat.id,
                                onClick = {
                                    onFilterChange(filter.copy(categoryId = cat.id))
                                    onUpdatePreferences { it.copy(mangaSelectedCategoryId = cat.id) }
                                },
                            )
                        }
                    }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)

                    if (localUpdateStatus.isRunning) {
                        Spacer(Modifier.height(10.dp))
                        DesktopLocalUpdateBanner(localUpdateStatus)
                    }
                    if (syncError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(syncError, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                    } else if (!syncMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = Ink.Surface,
                            border = BorderStroke(0.75.dp, Ink.Accent.copy(alpha = 0.45f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = syncMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Text,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = onDismissSyncMessage, modifier = Modifier.size(22.dp)) {
                                    Icon(Symbols.Close, t("Dismiss", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    if (visibleLibrary.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                DesktopMangaModeIcon(localMode = localMode, tint = Ink.Muted.copy(alpha = 0.65f), size = 38.dp, badgeRingColor = Ink.Background)
                                Text(
                                    if (filter.query.isNotBlank() || filter.hasActiveFilters) t("No matching series", "No hay series que coincidan")
                                    else t("This shelf is quiet", "Esta estantería está vacía"),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = Ink.Text,
                                )
                                Text(
                                    when {
                                        filter.query.isNotBlank() || filter.hasActiveFilters -> t("Try clearing a filter or searching another title.", "Prueba a quitar algún filtro o buscar otro título.")
                                        localMode && !hasLocalRepos -> t("Import CBZ, CBR, PDF, or EPUB comics, add a comic folder, or add a Mihon repository in Manga settings.", "Importa cómics CBZ, CBR, PDF o EPUB, añade una carpeta de cómics o configura un repositorio Mihon en Ajustes de manga.")
                                        localMode -> t("Import local comics, add a comic folder, or install sources in Browse → Extensions.", "Importa cómics locales, añade una carpeta de cómics o instala fuentes en Explorar → Extensiones.")
                                        else -> t("Import local comics, add a comic folder, or browse sources to add series.", "Importa cómics locales, añade una carpeta de cómics o explora fuentes para añadir series.")
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Ink.Muted,
                                )
                                if (library.isEmpty() && !filter.hasActiveFilters && filter.query.isBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = onImportLocalComic,
                                            shape = RoundedCornerShape(8.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                        ) {
                                            Icon(Symbols.File, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(t("Import comic", "Importar cómic"))
                                        }
                                        OutlinedButton(
                                            onClick = onAddComicFolder,
                                            shape = RoundedCornerShape(8.dp),
                                        ) {
                                            Icon(Symbols.FolderAdd, null, Modifier.size(15.dp), tint = Ink.Accent)
                                            Spacer(Modifier.width(6.dp))
                                            Text(t("Add comic folder", "Añadir carpeta"), color = Ink.Accent)
                                        }
                                    }
                                    if (localMode) {
                                        if (!hasLocalRepos) {
                                            TextButton(onClick = onOpenSettings) {
                                                Text(t("Open Manga settings", "Abrir ajustes de manga"), color = Ink.Muted)
                                            }
                                        } else {
                                            TextButton(
                                                onClick = {
                                                    browseSection = "extensions"
                                                    onOpenBrowseExtensions()
                                                },
                                            ) {
                                                Text(t("Browse extensions", "Ver extensiones"), color = Ink.Muted)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val cols = if (preferences.mangaGridColumns in 2..6) {
                            GridCells.Fixed(preferences.mangaGridColumns)
                        } else {
                            GridCells.FixedSize(size = 172.dp)
                        }
                        LazyVerticalGrid(
                            columns = cols,
                            horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.Start),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                            contentPadding = PaddingValues(bottom = 28.dp),
                        ) {
                            items(visibleLibrary, key = { it.series.id }) { entry ->
                                MangaGridCard(
                                    series = entry.series,
                                    selected = entry.series.id == selectedSeriesId,
                                    onClick = { onSelectSeries(entry.series.id) },
                                )
                            }
                        }
                    }
                }

                DesktopDestination.MANGA_UPDATES -> {
                    if (localUpdateStatus.isRunning) {
                        DesktopLocalUpdateBanner(localUpdateStatus)
                        Spacer(Modifier.height(12.dp))
                    }
                    if (updates.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(t("No recent chapter updates yet.", "Todavía no hay nuevos capítulos recientes."), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                                OutlinedButton(onClick = onRefreshLibrary, enabled = !syncing, shape = RoundedCornerShape(8.dp)) {
                                    Text(if (localMode) t("Check installed sources", "Comprobar fuentes instaladas") else t("Check for updates", "Buscar novedades"), color = Ink.Accent)
                                }
                            }
                        }
                    } else {
                        LazyColumn {
                            itemsIndexed(updates, key = { _, it -> it.chapter.id }) { idx, item ->
                                val series = item.series ?: return@itemsIndexed
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenChapter(series, item.chapter, listOf(item.chapter)) }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    DesktopCoverArtwork(series, Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(4.dp)))
                                    Column(Modifier.weight(1f)) {
                                        Text(series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(item.chapter.name, style = MaterialTheme.typography.bodySmall, color = if (item.chapter.isRead) Ink.Muted else Ink.Accent, maxLines = 1)
                                        val dateStr = if (item.chapter.uploadDate > 0L) formatLocalizedDate(item.chapter.uploadDate, includeYear = false, lang = lang) else ""
                                        Text(listOf(dateStr, item.chapter.scanlator).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    IconButton(onClick = { onDownloadChapter(series, item.chapter) }) {
                                        Icon(
                                            if (item.chapter.isDownloaded) Symbols.Downloaded else Symbols.Download,
                                            t("Download", "Descargar"),
                                            tint = if (item.chapter.isDownloaded) Ink.Accent else Ink.Muted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (idx < updates.lastIndex) {
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                }
                            }
                        }
                    }
                }

                DesktopDestination.MANGA_BROWSE -> {
                    // Exact Android Browse sub-sections: Sources (with Global Search) / Extensions / Migrate
                    when (browseSection) {
                        "sources" -> {
                            val activeSourceBrowse = sourceBrowse
                            if (activeSourceBrowse != null) {
                                // Per-source browse sub-screen (matching Android's SourceBrowseScreen)
                                var sourceQuery by remember(activeSourceBrowse.source.id) { mutableStateOf(activeSourceBrowse.query) }
                                var lastBrowseMode by remember(activeSourceBrowse.source.id) { mutableStateOf(SourceFetchType.POPULAR) }

                                Row(
                                    Modifier.fillMaxWidth().height(42.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    IconButton(onClick = onCloseSource, modifier = Modifier.size(34.dp)) {
                                        Icon(Symbols.Back, t("Back to sources", "Volver a fuentes"), tint = Ink.Text, modifier = Modifier.size(18.dp))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(activeSourceBrowse.source.displayName, style = MaterialTheme.typography.titleLarge, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(activeSourceBrowse.source.lang.uppercase(), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    DesktopSearchBar(
                                        value = sourceQuery,
                                        onValueChange = { sourceQuery = it },
                                        placeholder = t("Search ${activeSourceBrowse.source.displayName}…", "Buscar en ${activeSourceBrowse.source.displayName}…"),
                                        onSubmit = {
                                            if (sourceQuery.isNotBlank()) onSwitchSourceMode(SourceFetchType.SEARCH, sourceQuery)
                                        },
                                        submitEnabled = sourceQuery.isNotBlank(),
                                        submitBusy = activeSourceBrowse.loading && activeSourceBrowse.mode == SourceFetchType.SEARCH,
                                        onClear = { onSwitchSourceMode(lastBrowseMode, "") },
                                        modifier = Modifier.width(340.dp),
                                    )
                                }

                                Spacer(Modifier.height(10.dp))
                                val sourceModeTabs = buildList {
                                    add(DesktopUnderlineTab(SourceFetchType.POPULAR.name, t("Popular", "Populares")))
                                    if (activeSourceBrowse.source.supportsLatest) {
                                        add(DesktopUnderlineTab(SourceFetchType.LATEST.name, t("Latest", "Recientes")))
                                    }
                                    if (activeSourceBrowse.mode == SourceFetchType.SEARCH && activeSourceBrowse.query.isNotBlank()) {
                                        add(DesktopUnderlineTab(SourceFetchType.SEARCH.name, t("Search: ${activeSourceBrowse.query}", "Búsqueda: ${activeSourceBrowse.query}")))
                                    }
                                }
                                DesktopUnderlineTabBar(
                                    tabs = sourceModeTabs,
                                    selectedKey = activeSourceBrowse.mode.name,
                                    onSelect = { key ->
                                        when (key) {
                                            SourceFetchType.POPULAR.name -> {
                                                lastBrowseMode = SourceFetchType.POPULAR
                                                onSwitchSourceMode(SourceFetchType.POPULAR, "")
                                            }
                                            SourceFetchType.LATEST.name -> {
                                                lastBrowseMode = SourceFetchType.LATEST
                                                onSwitchSourceMode(SourceFetchType.LATEST, "")
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(14.dp))

                                when {
                                    activeSourceBrowse.loading && activeSourceBrowse.items.isEmpty() -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            CircularProgressIndicator(color = Ink.Accent)
                                        }
                                    }
                                    activeSourceBrowse.error != null && activeSourceBrowse.items.isEmpty() -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(activeSourceBrowse.error, style = MaterialTheme.typography.bodyMedium, color = Ink.Error)
                                                OutlinedButton(onClick = { onSwitchSourceMode(activeSourceBrowse.mode, activeSourceBrowse.query) }) {
                                                    Text(t("Retry", "Reintentar"), color = Ink.Accent)
                                                }
                                            }
                                        }
                                    }
                                    activeSourceBrowse.items.isEmpty() -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(t("No results", "Sin resultados"), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                                        }
                                    }
                                    else -> {
                                        LazyVerticalGrid(
                                            columns = GridCells.FixedSize(size = 164.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.Start),
                                            verticalArrangement = Arrangement.spacedBy(18.dp),
                                            contentPadding = PaddingValues(bottom = 28.dp),
                                        ) {
                                            items(activeSourceBrowse.items, key = { it.remoteId }) { m ->
                                                val inLib = m.inLibrary || m.remoteId in libraryRemoteIds
                                                val isSel = activeSelectedSeries?.remoteId == m.remoteId
                                                RemoteMangaBrowseCard(
                                                    manga = m,
                                                    inLibrary = inLib,
                                                    selected = isSel,
                                                    onClick = { onOpenRemoteSeries(m) },
                                                )
                                            }
                                            if (activeSourceBrowse.hasNextPage) {
                                                item(key = "load_more_src", span = { GridItemSpan(maxLineSpan) }) {
                                                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                                        if (activeSourceBrowse.loading) {
                                                            CircularProgressIndicator(Modifier.size(22.dp), color = Ink.Accent, strokeWidth = 2.dp)
                                                        } else {
                                                            OutlinedButton(onClick = onLoadMoreSourcePage) {
                                                                Text(t("Load more", "Cargar más"), color = Ink.Accent)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                // Main Sources + Global Search view (matching Android's MangaBrowseTab)
                                val anyGlobalLoading = globalSearchActive && globalSearchResults.any { it.loading }
                                val pinnedIds = preferences.mangaPinnedSources
                                val languages = remember(sources) {
                                    (listOf(DESKTOP_ALL_LANGUAGES) + sources.map { it.lang.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.distinct().sorted()).distinct()
                                }
                                val filteredSources = remember(sources, searchInput, selectedLang, globalSearchActive) {
                                    val needle = normalizeSearch(searchInput)
                                    sources.filter { src ->
                                        val langMatch = selectedLang == DESKTOP_ALL_LANGUAGES || src.lang.equals(selectedLang, ignoreCase = true)
                                        val textMatch = globalSearchActive || needle.isBlank() ||
                                            normalizeSearch(src.displayName).contains(needle) ||
                                            normalizeSearch(src.lang).contains(needle)
                                        langMatch && textMatch
                                    }
                                }
                                val pinnedSources = remember(filteredSources, pinnedIds) { filteredSources.filter { it.id in pinnedIds } }
                                val otherSources = remember(filteredSources, pinnedIds) { filteredSources.filter { it.id !in pinnedIds } }

                                Row(
                                    Modifier.fillMaxWidth().height(42.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    DesktopSearchBar(
                                        value = searchInput,
                                        onValueChange = { next ->
                                            searchInput = next
                                            if (next.isBlank() && globalSearchActive) {
                                                onClearGlobalSearch()
                                            }
                                        },
                                        placeholder = t("Search sources or titles globally…", "Buscar fuentes o títulos globalmente…"),
                                        onSubmit = {
                                            if (searchInput.isNotBlank()) onRunGlobalSearch(searchInput)
                                        },
                                        submitEnabled = searchInput.isNotBlank(),
                                        submitBusy = anyGlobalLoading,
                                        submitIcon = Symbols.Browse,
                                        submitLabel = t("Global", "Global"),
                                        onClear = onClearGlobalSearch,
                                        modifier = Modifier.width(420.dp),
                                    )
                                    if (globalSearchActive) {
                                        TextButton(onClick = {
                                            searchInput = ""
                                            onClearGlobalSearch()
                                        }) {
                                            Icon(Symbols.Back, null, Modifier.size(15.dp), tint = Ink.Accent)
                                            Spacer(Modifier.width(5.dp))
                                            Text(t("Sources", "Fuentes"), color = Ink.Accent)
                                        }
                                    }
                                }

                                Spacer(Modifier.height(14.dp))

                                if (globalSearchActive) {
                                    // Android-style Global Search results grouped by source with horizontal cover carousels
                                    if (globalSearchResults.isEmpty()) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(
                                                t("No sources installed to search.", "No hay fuentes instaladas para buscar."),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = Ink.Muted,
                                            )
                                        }
                                    } else {
                                        LazyColumn(
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(bottom = 28.dp),
                                        ) {
                                            itemsIndexed(
                                                globalSearchResults,
                                                key = { _, it -> "gs:${it.source.id}" },
                                            ) { idx, result ->
                                                val shape = fusedDesktopBrowseShape(idx, globalSearchResults.lastIndex)
                                                Column(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clip(shape)
                                                        .background(Ink.Surface),
                                                ) {
                                                    Column(
                                                        Modifier.fillMaxWidth().padding(16.dp),
                                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                                        Row(
                                                            Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        ) {
                                                            Text(
                                                                result.source.displayName,
                                                                color = Ink.Text,
                                                                style = MaterialTheme.typography.titleMedium,
                                                                modifier = Modifier.weight(1f),
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Text(
                                                                result.source.lang.uppercase(),
                                                                color = Ink.Muted,
                                                                style = MaterialTheme.typography.labelSmall,
                                                            )
                                                            if (!result.loading && result.items.isNotEmpty()) {
                                                                TextButton(
                                                                    onClick = { onOpenSource(result.source, globalSearchQuery) },
                                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                                ) {
                                                                    Text(t("More →", "Más →"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                                                }
                                                            }
                                                        }
                                                        when {
                                                            result.loading -> LinearProgressIndicator(
                                                                Modifier.fillMaxWidth().height(2.dp),
                                                                color = Ink.Accent,
                                                                trackColor = Ink.Line,
                                                            )
                                                            result.error != null -> Text(
                                                                result.error,
                                                                color = Ink.Muted,
                                                                style = MaterialTheme.typography.bodySmall,
                                                            )
                                                            result.items.isEmpty() -> Text(
                                                                t("No results", "Sin resultados"),
                                                                color = Ink.Muted,
                                                                style = MaterialTheme.typography.bodySmall,
                                                            )
                                                            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                                items(
                                                                    result.items.distinctBy { it.remoteId }.take(15),
                                                                    key = { "${result.source.id}:${it.remoteId}" },
                                                                ) { manga ->
                                                                    val inLib = manga.inLibrary || manga.remoteId in libraryRemoteIds
                                                                    val isSel = activeSelectedSeries?.remoteId == manga.remoteId
                                                                    Column(
                                                                        Modifier
                                                                            .width(104.dp)
                                                                            .clip(RoundedCornerShape(8.dp))
                                                                            .background(if (isSel) Ink.Raised else Color.Transparent)
                                                                            .border(
                                                                                1.dp,
                                                                                if (isSel) Ink.Accent else Color.Transparent,
                                                                                RoundedCornerShape(8.dp),
                                                                            )
                                                                            .pointerHoverIcon(PointerIcon.Hand)
                                                                            .clickable { onOpenRemoteSeries(manga) }
                                                                            .padding(4.dp),
                                                                    ) {
                                                                        Box {
                                                                            DesktopCoverArtwork(
                                                                                manga,
                                                                                Modifier
                                                                                    .width(96.dp)
                                                                                    .height(140.dp)
                                                                                    .clip(RoundedCornerShape(6.dp))
                                                                                    .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
                                                                            )
                                                                            if (inLib) {
                                                                                DesktopCoverCornerTag(
                                                                                    shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                                                                                    modifier = Modifier.align(Alignment.TopStart),
                                                                                ) {
                                                                                    Text(
                                                                                        t("In library", "En biblioteca"),
                                                                                        color = Ink.Accent,
                                                                                        fontSize = 9.sp,
                                                                                        lineHeight = 11.sp,
                                                                                        fontWeight = FontWeight.SemiBold,
                                                                                        maxLines = 1,
                                                                                    )
                                                                                }
                                                                            }
                                                                        }
                                                                        Spacer(Modifier.height(5.dp))
                                                                        Text(
                                                                            manga.title,
                                                                            color = Ink.Text,
                                                                            style = MaterialTheme.typography.bodySmall,
                                                                            maxLines = 2,
                                                                            overflow = TextOverflow.Ellipsis,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                    if (idx < globalSearchResults.lastIndex) {
                                                        HorizontalDivider(
                                                            modifier = Modifier.padding(horizontal = 16.dp),
                                                            thickness = 0.5.dp,
                                                            color = Ink.Line.copy(alpha = 0.45f),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    // Installed & Pinned Sources list (matching Android)
                                    if (languages.size > 2) {
                                        LazyRow(
                                            modifier = Modifier.padding(bottom = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            items(languages, key = { "lang:$it" }) { l ->
                                                MangaBrowsePill(
                                                    label = formatDesktopLanguageLabel(l, lang),
                                                    selected = selectedLang == l,
                                                    onClick = { selectedLang = l },
                                                )
                                            }
                                        }
                                    }

                                    if (sources.isEmpty()) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(t("No sources installed", "No hay fuentes instaladas"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                                Text(
                                                    when {
                                                        localMode && !hasLocalRepos -> t("Add an extension repository in Manga settings, then install sources from the Extensions tab.", "Añade un repositorio de extensiones en Ajustes de manga e instala fuentes desde la pestaña Extensiones.")
                                                        localMode -> t("Install sources from your added repositories in the Extensions tab.", "Instala fuentes desde tus repositorios añadidos en la pestaña Extensiones.")
                                                        else -> t("Install providers from your Suwayomi repository in the Extensions tab.", "Instala fuentes desde tu repositorio de Suwayomi en la pestaña Extensiones.")
                                                    },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Ink.Muted,
                                                )
                                                if (localMode && !hasLocalRepos) {
                                                    OutlinedButton(onClick = onOpenSettings) {
                                                        Text(t("Open Manga settings", "Abrir ajustes de manga"), color = Ink.Accent)
                                                    }
                                                } else {
                                                    OutlinedButton(onClick = { browseSection = "extensions" }) {
                                                        Text(t("Browse extensions", "Ver extensiones"), color = Ink.Accent)
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
                                            if (pinnedSources.isNotEmpty()) {
                                                item(key = "pinned_hdr") {
                                                    Text(
                                                        t("Pinned sources", "Fuentes fijadas"),
                                                        color = Ink.Accent,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                                                    )
                                                }
                                                itemsIndexed(pinnedSources, key = { _, it -> "pin:${it.id}" }) { idx, src ->
                                                    DesktopSourceListRow(
                                                        source = src,
                                                        pinned = true,
                                                        shape = fusedDesktopBrowseShape(idx, pinnedSources.lastIndex),
                                                        showDivider = idx < pinnedSources.lastIndex,
                                                        onOpen = { onOpenSource(src, null) },
                                                        onPin = { onTogglePinSource(src.id) },
                                                    )
                                                }
                                            }
                                            if (otherSources.isNotEmpty()) {
                                                item(key = "all_hdr") {
                                                    Text(
                                                        if (pinnedSources.isNotEmpty()) t("All sources", "Todas las fuentes") else t("Installed sources", "Fuentes instaladas"),
                                                        color = Ink.Muted,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        modifier = Modifier.padding(top = if (pinnedSources.isNotEmpty()) 18.dp else 4.dp, bottom = 8.dp),
                                                    )
                                                }
                                                itemsIndexed(otherSources, key = { _, it -> "src:${it.id}" }) { idx, src ->
                                                    DesktopSourceListRow(
                                                        source = src,
                                                        pinned = false,
                                                        shape = fusedDesktopBrowseShape(idx, otherSources.lastIndex),
                                                        showDivider = idx < otherSources.lastIndex,
                                                        onOpen = { onOpenSource(src, null) },
                                                        onPin = { onTogglePinSource(src.id) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        "extensions" -> {
                            var extSearch by remember { mutableStateOf("") }
                            var extLang by remember { mutableStateOf(DESKTOP_ALL_LANGUAGES) }
                            val extLanguages = remember(extensions) {
                                (listOf(DESKTOP_ALL_LANGUAGES) + extensions.map { it.lang.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.distinct().sorted()).distinct()
                            }
                            val filteredExts = remember(extensions, extSearch, extLang) {
                                val needle = normalizeSearch(extSearch)
                                extensions.filter { ext ->
                                    val langOk = extLang == DESKTOP_ALL_LANGUAGES || ext.lang.equals(extLang, ignoreCase = true)
                                    val textOk = needle.isBlank() ||
                                        normalizeSearch(ext.name).contains(needle) ||
                                        normalizeSearch(ext.pkgName).contains(needle) ||
                                        normalizeSearch(ext.lang).contains(needle)
                                    langOk && textOk
                                }
                            }
                            val outdatedExts = remember(filteredExts) { filteredExts.filter { it.isInstalled && it.hasUpdate } }
                            val installedExts = remember(filteredExts) { filteredExts.filter { it.isInstalled && !it.hasUpdate } }
                            val availableExts = remember(filteredExts) { filteredExts.filter { !it.isInstalled } }

                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                DesktopSearchBar(
                                    value = extSearch,
                                    onValueChange = { extSearch = it },
                                    placeholder = t("Search extensions…", "Buscar extensiones…"),
                                    modifier = Modifier.width(360.dp),
                                )
                                TextButton(onClick = onRefreshExtensions) {
                                    Icon(Symbols.Refresh, null, Modifier.size(15.dp), tint = Ink.Accent)
                                    Spacer(Modifier.width(4.dp))
                                    Text(t("Refresh", "Actualizar"), color = Ink.Accent)
                                }
                            }
                            if (extLanguages.size > 2) {
                                Spacer(Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(extLanguages, key = { "extlang:$it" }) { l ->
                                        MangaBrowsePill(
                                            label = formatDesktopLanguageLabel(l, lang),
                                            selected = extLang == l,
                                            onClick = { extLang = l },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            if (filteredExts.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            if (localMode && !hasLocalRepos) t("Add a Mihon extension repository in Manga settings to browse and install sources.", "Añade un repositorio de extensiones Mihon en Ajustes de manga para explorar e instalar fuentes.")
                                            else t("No matching extensions", "No hay extensiones que coincidan"),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Ink.Muted,
                                        )
                                        if (localMode && !hasLocalRepos) {
                                            OutlinedButton(onClick = onOpenSettings) {
                                                Text(t("Open Manga settings", "Abrir ajustes de manga"), color = Ink.Accent)
                                            }
                                        }
                                    }
                                }
                            } else {
                                LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
                                    if (outdatedExts.isNotEmpty()) {
                                        item(key = "hdr_upd") {
                                            Text(
                                                t("Updates available (${outdatedExts.size})", "Actualizaciones disponibles (${outdatedExts.size})"),
                                                color = Ink.Warm,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                                            )
                                        }
                                        itemsIndexed(outdatedExts, key = { _, it -> "upd:${it.pkgName}" }) { idx, ext ->
                                            DesktopExtensionRow(
                                                ext = ext,
                                                busy = ext.pkgName in extensionBusyPkgs,
                                                showDivider = idx < outdatedExts.lastIndex,
                                                onAction = onExtensionAction,
                                            )
                                        }
                                    }
                                    if (installedExts.isNotEmpty()) {
                                        item(key = "hdr_inst") {
                                            Text(
                                                t("Installed (${installedExts.size})", "Instaladas (${installedExts.size})"),
                                                color = Ink.Accent,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.padding(top = if (outdatedExts.isNotEmpty()) 14.dp else 4.dp, bottom = 6.dp),
                                            )
                                        }
                                        itemsIndexed(installedExts, key = { _, it -> "inst:${it.pkgName}" }) { idx, ext ->
                                            DesktopExtensionRow(
                                                ext = ext,
                                                busy = ext.pkgName in extensionBusyPkgs,
                                                showDivider = idx < installedExts.lastIndex,
                                                onAction = onExtensionAction,
                                            )
                                        }
                                    }
                                    if (availableExts.isNotEmpty()) {
                                        item(key = "hdr_avail") {
                                            Text(
                                                t("Available (${availableExts.size})", "Disponibles (${availableExts.size})"),
                                                color = Ink.Muted,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.padding(top = if (outdatedExts.isNotEmpty() || installedExts.isNotEmpty()) 14.dp else 4.dp, bottom = 6.dp),
                                            )
                                        }
                                        itemsIndexed(availableExts, key = { _, it -> "avail:${it.pkgName}" }) { idx, ext ->
                                            DesktopExtensionRow(
                                                ext = ext,
                                                busy = ext.pkgName in extensionBusyPkgs,
                                                showDivider = idx < availableExts.lastIndex,
                                                onAction = onExtensionAction,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        else -> {
                            Text(
                                if (localMode) t(
                                    "Select a library series to search alternative installed sources and transfer reading progress.",
                                    "Selecciona una serie de tu biblioteca para buscar fuentes instaladas alternativas y transferir el progreso de lectura.",
                                ) else t(
                                    "Select a library series to search alternative Suwayomi sources and transfer reading progress.",
                                    "Selecciona una serie de tu biblioteca para buscar fuentes alternativas en Suwayomi y transferir el progreso de lectura.",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                            Spacer(Modifier.height(12.dp))
                            LazyColumn {
                                itemsIndexed(library, key = { _, it -> it.series.id }) { idx, entry ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clickable { onSelectSeries(entry.series.id) }.padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(entry.series.title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                                            Text(entry.series.sourceName, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                        }
                                        Text(t("${entry.series.totalChapters} chapters", "${entry.series.totalChapters} capítulos"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    if (idx < library.lastIndex) {
                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }
                    }
                }

                DesktopDestination.MANGA_DOWNLOADED -> {
                    val downloadedSeries = remember(library) { library.filter { it.series.downloadedCount > 0 } }
                    Text(downloadsDirLabel, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    Spacer(Modifier.height(14.dp))
                    if (downloadedSeries.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(t("No downloaded manga chapters yet.", "Todavía no hay capítulos de manga descargados."), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                        }
                    } else {
                        LazyColumn {
                            itemsIndexed(downloadedSeries, key = { _, it -> it.series.id }) { idx, entry ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { onSelectSeries(entry.series.id) }.padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    DesktopCoverArtwork(entry.series, Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(4.dp)))
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                                        val count = entry.series.downloadedCount
                                        Text(
                                            if (count == 1) t("1 downloaded chapter", "1 capítulo descargado")
                                            else t("$count downloaded chapters", "$count capítulos descargados"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Ink.Accent,
                                        )
                                    }
                                    Text(entry.series.sourceName, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                }
                                if (idx < downloadedSeries.lastIndex) {
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                }
                            }
                        }
                    }
                }

                else -> {}
            }
        }

        // Right-hand Resizable Inspector: Filter Panel OR Server Queue Panel OR Series Detail Panel
        if (showFilterInspector && destination == DesktopDestination.MANGA_LIBRARY) {
            var filterWidthDp by remember(preferences.filterPanelWidthDp) {
                mutableStateOf(preferences.effectiveFilterPanelWidthDp.toFloat())
            }
            ResizablePanelDivider(
                currentWidthDp = filterWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_RIGHT_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_RIGHT_PANEL_DP.toFloat(),
                dragDirection = -1f,
                onWidthPreview = { filterWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(filterPanelWidthDp = committed) } },
            )
            MangaFilterInspectorPanel(
                widthDp = filterWidthDp,
                filter = filter,
                preferences = preferences,
                onFilterChange = onFilterChange,
                onUpdatePreferences = onUpdatePreferences,
                onClose = onCloseFilterInspector,
            )
        } else if (!localMode && serverQueuePanelOpen && destination == DesktopDestination.MANGA_DOWNLOADED && onToggleServerQueuePanel != null) {
            var queueWidthDp by remember(preferences.mangaDetailWidthDp) {
                mutableStateOf(preferences.effectiveMangaDetailWidthDp.toFloat())
            }
            ResizablePanelDivider(
                currentWidthDp = queueWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_RIGHT_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_RIGHT_PANEL_DP.toFloat(),
                dragDirection = -1f,
                onWidthPreview = { queueWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(mangaDetailWidthDp = committed) } },
            )
            SuwayomiServerQueueInspectorPanel(
                widthDp = queueWidthDp,
                status = serverDownloadStatus,
                onRefresh = { onRefreshServerQueue?.invoke() },
                onToggleRun = { onControlServerQueue?.invoke(!serverDownloadStatus.isRunning) },
                onClear = { onControlServerQueue?.invoke(null) },
                onDequeue = { id -> onDequeueServerChapter?.invoke(id) },
                onClose = onToggleServerQueuePanel,
            )
        } else if (
            activeSelectedSeries != null &&
            (destination == DesktopDestination.MANGA_LIBRARY || destination == DesktopDestination.MANGA_DOWNLOADED || destination == DesktopDestination.MANGA_BROWSE)
        ) {
            var detailWidthDp by remember(preferences.mangaDetailWidthDp) {
                mutableStateOf(preferences.effectiveMangaDetailWidthDp.toFloat())
            }
            ResizablePanelDivider(
                currentWidthDp = detailWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_RIGHT_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_RIGHT_PANEL_DP.toFloat(),
                dragDirection = -1f,
                onWidthPreview = { detailWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(mangaDetailWidthDp = committed) } },
            )
            MangaSeriesInspectorPanel(
                widthDp = detailWidthDp,
                series = activeSelectedSeries,
                chapters = selectedChapters,
                categories = categories,
                selectedCategoryIds = activeSelectedCategoryIds,
                onOpenChapter = { ch -> onOpenChapter(activeSelectedSeries, ch, selectedChapters) },
                onDownloadChapter = { ch -> onDownloadChapter(activeSelectedSeries, ch) },
                onMarkChapterRead = onMarkChapterRead,
                onToggleChapterBookmark = onToggleChapterBookmark,
                onSetReaderMode = { m -> onSetSeriesReaderMode(activeSelectedSeries.id, m) },
                onRefreshChapters = { onRefreshSeriesChapters(activeSelectedSeries) },
                onToggleInLibrary = { onToggleSeriesInLibrary(activeSelectedSeries) },
                onRemoveLocalComic = { onRemoveLocalComicSeries(activeSelectedSeries) },
                onAssignCategories = { nextIds -> onAssignSeriesCategories(activeSelectedSeries, nextIds) },
                onClose = { onSelectSeries(null) },
            )
        }
        }
    }
}

@Composable
private fun ShelfTabItem(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) Ink.Accent else Ink.Muted,
            )
            if (count != null) {
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) Ink.Accent.copy(alpha = 0.85f) else Ink.Muted.copy(alpha = 0.7f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .width(28.dp)
                .height(2.dp)
                .background(if (selected) Ink.Accent else Color.Transparent),
        )
    }
}

@Composable
private fun MangaGridCard(
    series: MangaSeriesEntity,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ink.Surface else Color.Transparent)
            .border(1.dp, if (selected) Ink.Accent.copy(alpha = 0.65f) else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(series, Modifier.fillMaxSize())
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
                                .padding(horizontal = 6.dp, vertical = 2.5.dp),
                        ) {
                            Text(
                                text = "${series.unreadCount}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink.OnAccent,
                            )
                        }
                    }
                    if (series.downloadedCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .background(Color(0xE00D1011))
                                .padding(horizontal = 6.dp, vertical = 2.5.dp),
                        ) {
                            Icon(Symbols.Downloaded, null, tint = Ink.Warm, modifier = Modifier.size(10.dp))
                            Text(
                                text = "${series.downloadedCount}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink.Warm,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (series.sourceName.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(series.sourceName, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MangaBrowsePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (selected) Ink.Accent.copy(alpha = 0.16f) else Ink.Surface.copy(alpha = 0.75f),
        border = BorderStroke(0.5.dp, if (selected) Ink.Accent.copy(alpha = 0.45f) else Ink.Line.copy(alpha = 0.45f)),
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
    ) {
        Text(
            label,
            color = if (selected) Ink.Accent else Ink.Muted,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun DesktopSourceListRow(
    source: RemoteMangaSource,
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
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Surface),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onOpen)
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopRemoteIcon(
                url = source.iconUrl,
                fallback = Symbols.Browse,
                tint = Ink.Accent,
                modifier = Modifier.size(26.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    source.displayName,
                    color = Ink.Text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            IconButton(onClick = onPin) {
                Icon(
                    Symbols.Pin,
                    if (pinned) t("Unpin source", "Desfijar fuente") else t("Pin source", "Fijar fuente"),
                    Modifier.size(17.dp),
                    tint = if (pinned) Ink.Warm else Ink.Muted,
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.5.dp,
                color = Ink.Line.copy(alpha = 0.45f),
            )
        }
    }
}

@Composable
private fun RemoteMangaBrowseCard(
    manga: RemoteMangaSeries,
    inLibrary: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ink.Surface else Color.Transparent)
            .border(1.dp, if (selected) Ink.Accent.copy(alpha = 0.65f) else Color.Transparent, RoundedCornerShape(10.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(RoundedCornerShape(6.dp))
                .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(manga, Modifier.fillMaxSize())
            if (inLibrary) {
                DesktopCoverCornerTag(
                    shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Text(
                        t("In library", "En biblioteca"),
                        color = Ink.Accent,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            manga.title,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (manga.sourceName.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(manga.sourceName, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DesktopLocalUpdateBanner(status: SuwayomiLibraryUpdateStatus) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Ink.Surface)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Symbols.Updates, null, Modifier.size(14.dp), tint = Ink.Accent)
            Text(
                if (status.totalJobs > 0) {
                    t("Checking installed sources · ${status.finishedJobs}/${status.totalJobs}", "Comprobando fuentes instaladas · ${status.finishedJobs}/${status.totalJobs}")
                } else {
                    t("Checking installed sources…", "Comprobando fuentes instaladas…")
                },
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            if (status.failedJobs > 0) {
                Text(t("${status.failedJobs} failed", "${status.failedJobs} fallidas"), style = MaterialTheme.typography.labelSmall, color = Ink.Error)
            }
        }
        if (status.totalJobs > 0) {
            LinearProgressIndicator(
                progress = { (status.finishedJobs.toFloat() / status.totalJobs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Ink.Accent,
                trackColor = Ink.Line.copy(alpha = 0.5f),
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Ink.Accent,
                trackColor = Ink.Line.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun DesktopExtensionRow(
    ext: RemoteMangaExtension,
    busy: Boolean,
    showDivider: Boolean,
    onAction: (String, Boolean?, Boolean?, Boolean?) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DesktopRemoteIcon(
            url = ext.iconUrl,
            fallback = Symbols.Extensions,
            tint = if (ext.hasUpdate) Ink.Warm else Ink.Accent,
            modifier = Modifier.size(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(ext.name, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                if (ext.lang.isNotBlank()) add(ext.lang.uppercase())
                if (ext.versionName.isNotBlank()) add("v${ext.versionName}")
                if (ext.isNsfw) add("18+")
            }.joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1)
        }
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.Accent)
        } else {
            when {
                ext.hasUpdate -> {
                    TextButton(onClick = { onAction(ext.pkgName, null, true, null) }) { Text(t("Update", "Actualizar"), color = Ink.Warm) }
                    TextButton(onClick = { onAction(ext.pkgName, null, null, true) }) { Text(t("Uninstall", "Desinstalar"), color = Ink.Muted) }
                }
                ext.isInstalled -> TextButton(onClick = { onAction(ext.pkgName, null, null, true) }) { Text(t("Uninstall", "Desinstalar"), color = Ink.Error) }
                else -> TextButton(onClick = { onAction(ext.pkgName, true, null, null) }) { Text(t("Install", "Instalar"), color = Ink.Accent) }
            }
        }
    }
    if (showDivider) {
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
    }
}

@Composable
private fun MangaSeriesInspectorPanel(
    widthDp: Float,
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    categories: List<MangaCategoryEntity> = emptyList(),
    selectedCategoryIds: Set<Int> = emptySet(),
    onOpenChapter: (MangaChapterEntity) -> Unit,
    onDownloadChapter: (MangaChapterEntity) -> Unit,
    onMarkChapterRead: (MangaChapterEntity, Boolean) -> Unit,
    onToggleChapterBookmark: (MangaChapterEntity) -> Unit,
    onSetReaderMode: (MangaReaderMode?) -> Unit,
    onRefreshChapters: () -> Unit,
    onToggleInLibrary: () -> Unit,
    onRemoveLocalComic: () -> Unit = {},
    onAssignCategories: (Set<Int>) -> Unit = {},
    onClose: () -> Unit,
) {
    val sortedDesc = remember(chapters) { sortMangaChaptersDescending(chapters) }
    val nextUnread = remember(chapters) { sortMangaChaptersAscending(chapters).firstOrNull { !it.isRead } ?: chapters.firstOrNull() }
    var confirmRemoveComic by remember(series.id) { mutableStateOf(false) }

    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        val lang = LocalAppLanguage.current
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (series.isLocalComic) t("Local comic details", "Detalles del cómic local")
                    else t("Series details", "Detalles de la serie"),
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.Muted,
                )
                Row {
                    if (!series.isLocalComic) {
                        IconButton(onClick = onRefreshChapters, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Refresh, t("Refresh chapters", "Actualizar capítulos"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DesktopCoverArtwork(series, Modifier.size(84.dp, 122.dp).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(series.title, style = MaterialTheme.typography.titleLarge, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (series.author.isNotBlank()) Text(series.author, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    val chCount = maxOf(series.totalChapters, chapters.size)
                    val chLabel = if (chCount == 1) t("1 chapter", "1 capítulo") else t("$chCount chapters", "$chCount capítulos")
                    Text(
                        if (series.isLocalComic) chLabel else "${series.localizedStatusLabel()} · $chLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Warm,
                    )
                    if (series.sourceName.isNotBlank()) Text(series.sourceName, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    Spacer(Modifier.height(2.dp))
                    if (series.isLocalComic) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { confirmRemoveComic = true }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Symbols.Delete, null, tint = Ink.Error, modifier = Modifier.size(14.dp))
                            Text(
                                t("Remove from library", "Quitar de la biblioteca"),
                                style = MaterialTheme.typography.labelMedium,
                                color = Ink.Error,
                                maxLines = 1,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(onClick = onToggleInLibrary)
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                if (series.inLibrary) Symbols.Check else Symbols.Add,
                                null,
                                tint = if (series.inLibrary) Ink.Accent else Ink.Muted,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                if (series.inLibrary) t("In library", "En biblioteca") else t("Add to library", "Añadir a biblioteca"),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (series.inLibrary) Ink.Accent else Ink.Text,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (nextUnread != null) {
                Button(
                    onClick = { onOpenChapter(nextUnread) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Symbols.Play, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (series.inLibrary) "${t("Continue", "Continuar")} · ${nextUnread.name}" else "${t("Read", "Leer")} · ${nextUnread.name}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // Clean flat reader mode selector tray (no outlined pills)
            val modeOptions: List<MangaReaderMode?> = listOf(null) + MangaReaderMode.entries
            CleanSegmentedTray(
                options = modeOptions,
                selected = series.readerModeOverride,
                labelOf = { m -> SharedLabels.mangaReaderModeShort(m?.name, lang) },
                onSelect = onSetReaderMode,
                modifier = Modifier.fillMaxWidth(),
            )

            val customShelves = remember(categories) { categories.filterNot { it.isDefault && it.id == 0 } }
            if (series.inLibrary && customShelves.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(customShelves, key = { "shelf:${it.id}" }) { cat ->
                        val assigned = cat.id in selectedCategoryIds
                        MangaBrowsePill(
                            label = cat.name,
                            selected = assigned,
                            onClick = {
                                val next = if (assigned) selectedCategoryIds - cat.id else selectedCategoryIds + cat.id
                                onAssignCategories(next)
                            },
                        )
                    }
                }
            }

            if (series.description.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(series.description, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
            DesktopSectionLabel(t("Chapters (${sortedDesc.size})", "Capítulos (${sortedDesc.size})"), topPadding = 12.dp)

            // Clean flat hairline-separated chapter list (no boxed pills per chapter!)
            LazyColumn(modifier = Modifier.weight(1f)) {
                itemsIndexed(sortedDesc, key = { _, it -> it.id }) { idx, ch ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenChapter(ch) }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                ch.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ch.isRead) Ink.Muted else Ink.Text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildList {
                                if (ch.scanlator.isNotBlank()) add(ch.scanlator)
                                if (ch.isLocalComicFile) {
                                    if (ch.localBytes > 0L) add(formatBytes(ch.localBytes))
                                } else {
                                    if (ch.isDownloaded) add(tr("Downloaded", "Descargado", lang))
                                    else if (ch.isDownloadActive) add(tr("Downloading…", "Descargando…", lang))
                                }
                            }.joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Text(meta, style = MaterialTheme.typography.labelSmall, color = if (!ch.isLocalComicFile && ch.isDownloaded) Ink.Accent else Ink.Muted, maxLines = 1)
                            }
                        }
                        IconButton(onClick = { onMarkChapterRead(ch, !ch.isRead) }, modifier = Modifier.size(28.dp)) {
                            Icon(if (ch.isRead) Symbols.Check else Symbols.Unread, t("Toggle read", "Cambiar estado de lectura"), tint = if (ch.isRead) Ink.Accent else Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                        IconButton(onClick = { onToggleChapterBookmark(ch) }, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Bookmark, t("Bookmark", "Marcador"), tint = if (ch.isBookmarked) Ink.Warm else Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                        if (ch.isLocalComicFile) {
                            if (!ch.localPath.isNullOrBlank()) {
                                IconButton(
                                    onClick = { WindowsPlatform.openInFileManager(File(ch.localPath)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Symbols.Export, t("Show in folder", "Mostrar en carpeta"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                                }
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    if (ch.isDownloaded && !ch.localPath.isNullOrBlank()) {
                                        WindowsPlatform.openInFileManager(File(ch.localPath))
                                    } else {
                                        onDownloadChapter(ch)
                                    }
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    if (ch.isDownloaded) Symbols.Downloaded else Symbols.Download,
                                    t("Download chapter", "Descargar capítulo"),
                                    tint = if (ch.isDownloaded) Ink.Accent else Ink.Muted,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                    if (idx < sortedDesc.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                    }
                }
            }
        }
    }

    if (confirmRemoveComic) {
        AlertDialog(
            onDismissRequest = { confirmRemoveComic = false },
            title = { Text(t("Remove local comic?", "¿Quitar cómic local?")) },
            text = {
                Text(
                    t(
                        "Remove \"${series.title}\" from your library? Original files in watched folders stay untouched on disk.",
                        "¿Quitar \"${series.title}\" de tu biblioteca? Los archivos originales en carpetas locales permanecerán intactos en disco.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoveComic = false
                        onRemoveLocalComic()
                    },
                ) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveComic = false }) { Text(t("Cancel", "Cancelar")) }
            },
        )
    }
}

@Composable
private fun MangaFilterInspectorPanel(
    widthDp: Float,
    filter: MangaLibraryFilter,
    preferences: DesktopAppPreferences,
    onFilterChange: (MangaLibraryFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        val lang = LocalAppLanguage.current
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Display & filter", "Visualización y filtros"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }
            }
            DesktopSectionLabel(t("Grid columns", "Columnas de la cuadrícula"), topPadding = 14.dp)
            CleanSegmentedTray(
                options = listOf(0, 3, 4, 5, 6),
                selected = preferences.mangaGridColumns,
                labelOf = { if (it == 0) tr("Auto", "Auto", lang) else "$it" },
                onSelect = { cols -> onUpdatePreferences { it.copy(mangaGridColumns = cols) } },
                modifier = Modifier.fillMaxWidth(),
            )
            DesktopSectionLabel(t("Sort by", "Ordenar por"))
            MangaSort.entries.forEach { s ->
                val active = filter.sort == s
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val asc = if (active) !filter.ascending else filter.ascending
                            onFilterChange(filter.copy(sort = s, ascending = asc))
                            onUpdatePreferences { it.copy(mangaSort = s, mangaSortAscending = asc) }
                        }
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(s.localizedLabel(), style = MaterialTheme.typography.bodyMedium, color = if (active) Ink.Accent else Ink.Text)
                    if (active) Text(if (filter.ascending) t("Asc ↑", "Asc. ↑") else t("Desc ↓", "Desc. ↓"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
            }
            DesktopSectionLabel(t("Filter", "Filtro"))
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Unread only", "Solo sin leer"), style = MaterialTheme.typography.bodyMedium)
                Switch(filter.unreadOnly, { onFilterChange(filter.copy(unreadOnly = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Downloaded only", "Solo descargados"), style = MaterialTheme.typography.bodyMedium)
                Switch(filter.downloadedOnly, { onFilterChange(filter.copy(downloadedOnly = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Bookmarked only", "Solo con marcador"), style = MaterialTheme.typography.bodyMedium)
                Switch(filter.bookmarkedOnly, { onFilterChange(filter.copy(bookmarkedOnly = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Push caught-up to bottom", "Mover al día al final"), style = MaterialTheme.typography.bodyMedium)
                Switch(
                    filter.pushCaughtUpToBottom,
                    {
                        onFilterChange(filter.copy(pushCaughtUpToBottom = it))
                        onUpdatePreferences { p -> p.copy(mangaPushCaughtUpToBottom = it) }
                    },
                )
            }
        }
    }
}

@Composable
private fun SuwayomiServerQueueInspectorPanel(
    widthDp: Float,
    status: SuwayomiServerDownloadStatus,
    onRefresh: () -> Unit,
    onToggleRun: () -> Unit,
    onClear: () -> Unit,
    onDequeue: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t("Server download queue", "Cola de descargas del servidor"),
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.Muted,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Refresh, t("Refresh", "Actualizar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    status.queue.isEmpty() -> if (status.isRunning) t("Idle · downloader running", "Inactivo · descargador activo") else t("Queue is empty", "La cola está vacía")
                    else -> t(
                        "${status.queue.size} queued · ${if (status.isRunning) "Running" else "Paused"}",
                        "${status.queue.size} en cola · ${if (status.isRunning) "En ejecución" else "En pausa"}",
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onToggleRun,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (status.isRunning) Ink.Raised else Ink.Accent,
                        contentColor = if (status.isRunning) Ink.Text else Ink.OnAccent,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(if (status.isRunning) Symbols.Pause else Symbols.Play, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (status.isRunning) t("Pause", "Pausar") else t("Start", "Iniciar"))
                }
                OutlinedButton(
                    onClick = onClear,
                    enabled = status.queue.isNotEmpty(),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(t("Clear queue", "Vaciar cola"), color = if (status.queue.isNotEmpty()) Ink.Error else Ink.Muted)
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            if (status.queue.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        t("No chapters queued on Suwayomi-Server.", "No hay capítulos en cola en Suwayomi-Server."),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    itemsIndexed(status.queue, key = { idx, item -> "sq:${item.chapterRemoteId}:$idx" }) { idx, item ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.mangaTitle.ifBlank { "Manga #${item.mangaRemoteId}" }, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val stateLabel = SharedLabels.serverDownloadItemState(item.state, lang)
                                    Text("${item.chapterName} · $stateLabel", style = MaterialTheme.typography.labelSmall, color = if (item.state.equals("ERROR", true)) Ink.Error else Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { onDequeue(item.chapterRemoteId) }, modifier = Modifier.size(26.dp)) {
                                    Icon(Symbols.Close, t("Remove from queue", "Quitar de la cola"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                                }
                            }
                            if (item.state.equals("DOWNLOADING", ignoreCase = true) && item.progress.isFinite()) {
                                LinearProgressIndicator(
                                    progress = { item.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(2.dp),
                                    color = Ink.Accent,
                                    trackColor = Ink.Line.copy(alpha = 0.5f),
                                )
                            }
                        }
                        if (idx < status.queue.lastIndex) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                        }
                    }
                }
            }
        }
    }
}
