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
    categories: List<MangaCategoryEntity>,
    library: List<MangaSeriesWithCategories>,
    updates: List<MangaChapterWithSeries>,
    filter: MangaLibraryFilter,
    preferences: DesktopAppPreferences,
    syncing: Boolean,
    syncError: String?,
    selectedSeriesId: String?,
    selectedSeries: MangaSeriesEntity?,
    selectedChapters: List<MangaChapterEntity>,
    sources: List<RemoteMangaSource>,
    extensions: List<RemoteMangaExtension>,
    globalSearchQuery: String,
    globalSearchActive: Boolean,
    globalSearchResults: List<DesktopGlobalSearchSourceResult>,
    sourceBrowse: DesktopSourceBrowseState?,
    showFilterInspector: Boolean,
    downloadsDirLabel: String,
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
) {
    val visibleCategories = remember(categories) { categories.filterNot { it.hidden } }
    val visibleLibrary = remember(library, filter) { filterAndSortMangaLibrary(library, filter) }
    val libraryRemoteIds = remember(library) { library.mapTo(HashSet()) { it.series.remoteId } }
    val activeSelectedSeries = selectedSeries ?: library.firstOrNull { it.series.id == selectedSeriesId }?.series

    if (!connected && library.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().background(Ink.Background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Symbols.Manga, null, tint = Ink.Muted.copy(alpha = 0.5f), modifier = Modifier.size(42.dp))
                Text(t("Connect Suwayomi-Server", "Conectar Suwayomi-Server"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                Text(
                    t(
                        "Sync shelves, manga/manhwa/manhua libraries, chapters, extensions, and reading progress.",
                        "Sincroniza estanterías, bibliotecas de manga, manhwa y manhua, capítulos, extensiones y progreso de lectura.",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Muted,
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onOpenServers,
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                ) {
                    Text(t("Connect server", "Conectar servidor"))
                }
            }
        }
        return
    }

    Row(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 22.dp)) {
            when (destination) {
                DesktopDestination.MANGA_LIBRARY -> {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(t("Library", "Biblioteca"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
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
                        DesktopSearchBar(
                            value = filter.query,
                            onValueChange = { onFilterChange(filter.copy(query = it)) },
                            placeholder = t("Search your library", "Busca en tu biblioteca"),
                            modifier = Modifier.width(320.dp),
                        )
                    }

                    // Clean flat underline tab strip for Shelves (no outlined FilterChip pills!)
                    Spacer(Modifier.height(14.dp))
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

                    if (syncError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(syncError, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                    }

                    Spacer(Modifier.height(16.dp))

                    val cols = if (preferences.mangaGridColumns in 2..6) {
                        GridCells.Fixed(preferences.mangaGridColumns)
                    } else {
                        GridCells.Adaptive(minSize = 156.dp)
                    }
                    LazyVerticalGrid(
                        columns = cols,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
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

                DesktopDestination.MANGA_UPDATES -> {
                    val lang = LocalAppLanguage.current
                    Text(t("Updates", "Novedades"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
                    Spacer(Modifier.height(16.dp))
                    if (updates.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(t("No recent chapter updates yet.", "Todavía no hay nuevos capítulos recientes."), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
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
                    val lang = LocalAppLanguage.current
                    var browseSection by remember { mutableStateOf("sources") }
                    var searchInput by remember { mutableStateOf(globalSearchQuery) }
                    var selectedLang by remember { mutableStateOf(DESKTOP_ALL_LANGUAGES) }

                    LaunchedEffect(globalSearchQuery, globalSearchActive) {
                        if (globalSearchActive && globalSearchQuery.isNotBlank() && searchInput != globalSearchQuery) {
                            searchInput = globalSearchQuery
                        }
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(t("Browse", "Explorar"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
                        CleanSegmentedTray(
                            options = listOf("sources", "extensions", "migrate"),
                            selected = browseSection,
                            labelOf = {
                                when (it) {
                                    "sources" -> tr("Sources", "Fuentes", lang)
                                    "extensions" -> tr("Extensions", "Extensiones", lang)
                                    else -> tr("Migrate", "Migrar", lang)
                                }
                            },
                            onSelect = { browseSection = it },
                            modifier = Modifier.width(300.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))

                    when (browseSection) {
                        "sources" -> {
                            val activeSourceBrowse = sourceBrowse
                            if (activeSourceBrowse != null) {
                                // Per-source browse sub-screen (matching Android's SourceBrowseScreen)
                                var sourceQuery by remember(activeSourceBrowse.source.id) { mutableStateOf(activeSourceBrowse.query) }
                                var lastBrowseMode by remember(activeSourceBrowse.source.id) { mutableStateOf(SourceFetchType.POPULAR) }

                                Row(
                                    Modifier.fillMaxWidth(),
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

                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    MangaBrowsePill(
                                        label = t("Popular", "Populares"),
                                        selected = activeSourceBrowse.mode == SourceFetchType.POPULAR,
                                        onClick = {
                                            lastBrowseMode = SourceFetchType.POPULAR
                                            onSwitchSourceMode(SourceFetchType.POPULAR, "")
                                        },
                                    )
                                    if (activeSourceBrowse.source.supportsLatest) {
                                        MangaBrowsePill(
                                            label = t("Latest", "Recientes"),
                                            selected = activeSourceBrowse.mode == SourceFetchType.LATEST,
                                            onClick = {
                                                lastBrowseMode = SourceFetchType.LATEST
                                                onSwitchSourceMode(SourceFetchType.LATEST, "")
                                            },
                                        )
                                    }
                                    if (activeSourceBrowse.mode == SourceFetchType.SEARCH && activeSourceBrowse.query.isNotBlank()) {
                                        MangaBrowsePill(
                                            label = t("Search: ${activeSourceBrowse.query}", "Búsqueda: ${activeSourceBrowse.query}"),
                                            selected = true,
                                            onClick = {},
                                        )
                                    }
                                }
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
                                            columns = GridCells.Adaptive(minSize = 148.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp),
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
                                    Modifier.fillMaxWidth(),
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
                                        submitLabel = if (anyGlobalLoading) t("Searching…", "Buscando…") else t("Global", "Global"),
                                        onClear = onClearGlobalSearch,
                                        modifier = Modifier.weight(1f).widthIn(max = 460.dp),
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
                                                                                Surface(
                                                                                    color = Ink.Background.copy(alpha = 0.9f),
                                                                                    shape = RoundedCornerShape(6.dp),
                                                                                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
                                                                                ) {
                                                                                    Text(
                                                                                        t("In library", "En biblioteca"),
                                                                                        color = Ink.Accent,
                                                                                        fontSize = 9.sp,
                                                                                        lineHeight = 12.sp,
                                                                                        maxLines = 1,
                                                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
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
                                                    t("Install providers from your Suwayomi repository in the Extensions tab.", "Instala fuentes desde tu repositorio de Suwayomi en la pestaña Extensiones."),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Ink.Muted,
                                                )
                                                OutlinedButton(onClick = { browseSection = "extensions" }) {
                                                    Text(t("Browse extensions", "Ver extensiones"), color = Ink.Accent)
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
                            LazyColumn {
                                itemsIndexed(extensions, key = { _, it -> it.pkgName }) { idx, ext ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(ext.name, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                                            Text("${ext.lang.uppercase()} · v${ext.versionName}", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                        }
                                        when {
                                            ext.hasUpdate -> TextButton(onClick = { onExtensionAction(ext.pkgName, null, true, null) }) { Text(t("Update", "Actualizar")) }
                                            ext.isInstalled -> TextButton(onClick = { onExtensionAction(ext.pkgName, null, null, true) }) { Text(t("Uninstall", "Desinstalar"), color = Ink.Error) }
                                            else -> TextButton(onClick = { onExtensionAction(ext.pkgName, true, null, null) }) { Text(t("Install", "Instalar")) }
                                        }
                                    }
                                    if (idx < extensions.lastIndex) {
                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }

                        else -> {
                            Text(
                                t(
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
                    Text(t("Downloaded", "Descargados"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
                    Spacer(Modifier.height(4.dp))
                    Text(downloadsDirLabel, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    Spacer(Modifier.height(16.dp))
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

        // Right-hand Resizable Inspector: Filter Panel OR Series Detail Panel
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
                onOpenChapter = { ch -> onOpenChapter(activeSelectedSeries, ch, selectedChapters) },
                onDownloadChapter = { ch -> onDownloadChapter(activeSelectedSeries, ch) },
                onMarkChapterRead = onMarkChapterRead,
                onToggleChapterBookmark = onToggleChapterBookmark,
                onSetReaderMode = { m -> onSetSeriesReaderMode(activeSelectedSeries.id, m) },
                onRefreshChapters = { onRefreshSeriesChapters(activeSelectedSeries) },
                onToggleInLibrary = { onToggleSeriesInLibrary(activeSelectedSeries) },
                onClose = { onSelectSeries(null) },
            )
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
            .clickable(onClick = onClick)
            .padding(if (selected) 8.dp else 4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, if (selected) Ink.Accent else Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(series, Modifier.fillMaxSize())
            if (series.unreadCount > 0) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Ink.Accent,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                ) {
                    Text(
                        text = "${series.unreadCount}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink.OnAccent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (series.downloadedCount > 0) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xCC0D1011),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) {
                    Text(
                        text = "↓ ${series.downloadedCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Accent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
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
        shape = RoundedCornerShape(10.dp),
        color = if (selected) Ink.Accent.copy(alpha = 0.18f) else Ink.Surface,
        border = BorderStroke(0.5.dp, if (selected) Ink.Accent.copy(alpha = 0.5f) else Ink.Line.copy(alpha = 0.6f)),
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
    ) {
        Text(
            label,
            color = if (selected) Ink.Accent else Ink.Text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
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
            Icon(Symbols.Browse, null, Modifier.size(19.dp), tint = Ink.Accent)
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
            .border(1.dp, if (selected) Ink.Accent else Color.Transparent, RoundedCornerShape(10.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(if (selected) 8.dp else 4.dp),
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
                Surface(
                    color = Ink.Background.copy(alpha = 0.9f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                ) {
                    Text(
                        t("In library", "En biblioteca"),
                        color = Ink.Accent,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
private fun MangaSeriesInspectorPanel(
    widthDp: Float,
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    onOpenChapter: (MangaChapterEntity) -> Unit,
    onDownloadChapter: (MangaChapterEntity) -> Unit,
    onMarkChapterRead: (MangaChapterEntity, Boolean) -> Unit,
    onToggleChapterBookmark: (MangaChapterEntity) -> Unit,
    onSetReaderMode: (MangaReaderMode?) -> Unit,
    onRefreshChapters: () -> Unit,
    onToggleInLibrary: () -> Unit,
    onClose: () -> Unit,
) {
    val sortedDesc = remember(chapters) { sortMangaChaptersDescending(chapters) }
    val nextUnread = remember(chapters) { sortMangaChaptersAscending(chapters).firstOrNull { !it.isRead } ?: chapters.firstOrNull() }

    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        val lang = LocalAppLanguage.current
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Series details", "Detalles de la serie"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                Row {
                    IconButton(onClick = onRefreshChapters, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Refresh, t("Refresh chapters", "Actualizar capítulos"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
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
                    Text("${series.localizedStatusLabel()} · ${t("${maxOf(series.totalChapters, chapters.size)} chapters", "${maxOf(series.totalChapters, chapters.size)} capítulos")}", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    if (series.sourceName.isNotBlank()) Text(series.sourceName, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nextUnread != null) {
                    Button(
                        onClick = { onOpenChapter(nextUnread) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                        shape = RoundedCornerShape(10.dp),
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
                OutlinedButton(
                    onClick = onToggleInLibrary,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.75.dp, if (series.inLibrary) Ink.Accent.copy(alpha = 0.6f) else Ink.Line),
                    modifier = if (nextUnread == null) Modifier.fillMaxWidth() else Modifier,
                ) {
                    Icon(
                        if (series.inLibrary) Symbols.Check else Symbols.Add,
                        null,
                        tint = if (series.inLibrary) Ink.Accent else Ink.Text,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (series.inLibrary) t("In library", "En biblioteca") else t("Add to library", "Añadir"),
                        color = if (series.inLibrary) Ink.Accent else Ink.Text,
                        maxLines = 1,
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
                                if (ch.isDownloaded) add(tr("Downloaded", "Descargado", lang))
                                else if (ch.isDownloadActive) add(tr("Downloading…", "Descargando…", lang))
                            }.joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Text(meta, style = MaterialTheme.typography.labelSmall, color = if (ch.isDownloaded) Ink.Accent else Ink.Muted, maxLines = 1)
                            }
                        }
                        IconButton(onClick = { onMarkChapterRead(ch, !ch.isRead) }, modifier = Modifier.size(28.dp)) {
                            Icon(if (ch.isRead) Symbols.Check else Symbols.Unread, t("Toggle read", "Cambiar estado de lectura"), tint = if (ch.isRead) Ink.Accent else Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                        IconButton(onClick = { onToggleChapterBookmark(ch) }, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Bookmark, t("Bookmark", "Marcador"), tint = if (ch.isBookmarked) Ink.Warm else Ink.Muted, modifier = Modifier.size(15.dp))
                        }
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
                    if (idx < sortedDesc.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                    }
                }
            }
        }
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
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
