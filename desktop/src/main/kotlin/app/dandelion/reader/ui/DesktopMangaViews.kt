package app.dandelion.reader.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import java.io.File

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
    selectedChapters: List<MangaChapterEntity>,
    sources: List<RemoteMangaSource>,
    extensions: List<RemoteMangaExtension>,
    browseResults: List<RemoteMangaSeries>,
    browseBusy: Boolean,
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
    onBrowseSource: (String, SourceFetchType, String) -> Unit,
    onAddRemoteToLibrary: (RemoteMangaSeries) -> Unit,
    onExtensionAction: (String, Boolean?, Boolean?, Boolean?) -> Unit,
    onOpenServers: () -> Unit,
) {
    val visibleCategories = remember(categories) { categories.filterNot { it.hidden } }
    val visibleLibrary = remember(library, filter) { filterAndSortMangaLibrary(library, filter) }
    val selectedEntry = remember(library, selectedSeriesId) { library.firstOrNull { it.series.id == selectedSeriesId } }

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
                                    DesktopCoverArtwork(series.coverPath, series.title, series.author, series.id, Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(4.dp)))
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
                    // Exact Android Browse sub-sections: Sources / Extensions / Migrate
                    val lang = LocalAppLanguage.current
                    var browseSection by remember { mutableStateOf("sources") }
                    var selectedSourceId by remember(sources) { mutableStateOf(sources.firstOrNull()?.id.orEmpty()) }
                    var searchInput by remember { mutableStateOf("") }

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
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                DesktopSearchBar(
                                    value = searchInput,
                                    onValueChange = { searchInput = it },
                                    placeholder = t("Search sources…", "Buscar en fuentes…"),
                                    modifier = Modifier.width(280.dp),
                                )
                                Button(
                                    onClick = {
                                        if (selectedSourceId.isNotBlank()) {
                                            onBrowseSource(
                                                selectedSourceId,
                                                if (searchInput.isBlank()) SourceFetchType.POPULAR else SourceFetchType.SEARCH,
                                                searchInput,
                                            )
                                        }
                                    },
                                    enabled = selectedSourceId.isNotBlank() && !browseBusy,
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                ) {
                                    Text(
                                        when {
                                            browseBusy -> t("Loading…", "Cargando…")
                                            searchInput.isBlank() -> t("Popular", "Populares")
                                            else -> t("Search", "Buscar")
                                        },
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                sources.forEach { src ->
                                    ShelfTabItem(
                                        label = "${src.displayName} (${src.lang.uppercase()})",
                                        count = null,
                                        selected = selectedSourceId == src.id,
                                        onClick = {
                                            selectedSourceId = src.id
                                            onBrowseSource(src.id, SourceFetchType.POPULAR, "")
                                        },
                                    )
                                }
                            }
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                            Spacer(Modifier.height(14.dp))
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 156.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                items(browseResults, key = { it.remoteId }) { m ->
                                    Column {
                                        DesktopCoverArtwork(null, m.title, m.author, m.remoteId.toString(), Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(6.dp)))
                                        Spacer(Modifier.height(6.dp))
                                        Text(m.title, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        TextButton(
                                            onClick = { onAddRemoteToLibrary(m) },
                                            contentPadding = PaddingValues(horizontal = 0.dp),
                                        ) {
                                            Text(if (m.inLibrary) t("In library", "En la biblioteca") else t("Add to library", "Añadir a la biblioteca"), style = MaterialTheme.typography.labelSmall)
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
                                    DesktopCoverArtwork(entry.series.coverPath, entry.series.title, entry.series.author, entry.series.id, Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(4.dp)))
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

        // Right-hand Inspector: Filter Panel OR Series Detail Panel
        if (showFilterInspector && destination == DesktopDestination.MANGA_LIBRARY) {
            VerticalDivider(color = Ink.Line)
            MangaFilterInspectorPanel(
                filter = filter,
                preferences = preferences,
                onFilterChange = onFilterChange,
                onUpdatePreferences = onUpdatePreferences,
                onClose = onCloseFilterInspector,
            )
        } else if (selectedEntry != null && (destination == DesktopDestination.MANGA_LIBRARY || destination == DesktopDestination.MANGA_DOWNLOADED)) {
            VerticalDivider(color = Ink.Line)
            MangaSeriesInspectorPanel(
                series = selectedEntry.series,
                chapters = selectedChapters,
                onOpenChapter = { ch -> onOpenChapter(selectedEntry.series, ch, selectedChapters) },
                onDownloadChapter = { ch -> onDownloadChapter(selectedEntry.series, ch) },
                onMarkChapterRead = onMarkChapterRead,
                onToggleChapterBookmark = onToggleChapterBookmark,
                onSetReaderMode = { m -> onSetSeriesReaderMode(selectedEntry.series.id, m) },
                onRefreshChapters = { onRefreshSeriesChapters(selectedEntry.series) },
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
            DesktopCoverArtwork(series.coverPath, series.title, series.author, series.id, Modifier.fillMaxSize())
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
private fun MangaSeriesInspectorPanel(
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    onOpenChapter: (MangaChapterEntity) -> Unit,
    onDownloadChapter: (MangaChapterEntity) -> Unit,
    onMarkChapterRead: (MangaChapterEntity, Boolean) -> Unit,
    onToggleChapterBookmark: (MangaChapterEntity) -> Unit,
    onSetReaderMode: (MangaReaderMode?) -> Unit,
    onRefreshChapters: () -> Unit,
    onClose: () -> Unit,
) {
    val sortedDesc = remember(chapters) { sortMangaChaptersDescending(chapters) }
    val nextUnread = remember(chapters) { sortMangaChaptersAscending(chapters).firstOrNull { !it.isRead } ?: chapters.firstOrNull() }

    Surface(color = Ink.Surface, modifier = Modifier.width(380.dp).fillMaxHeight()) {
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
                DesktopCoverArtwork(series.coverPath, series.title, series.author, series.id, Modifier.size(84.dp, 122.dp).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(series.title, style = MaterialTheme.typography.titleLarge, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (series.author.isNotBlank()) Text(series.author, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    Text("${series.localizedStatusLabel()} · ${t("${series.totalChapters} chapters", "${series.totalChapters} capítulos")}", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    if (series.sourceName.isNotBlank()) Text(series.sourceName, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                }
            }
            Spacer(Modifier.height(12.dp))
            if (nextUnread != null) {
                Button(
                    onClick = { onOpenChapter(nextUnread) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Symbols.Play, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("${t("Continue", "Continuar")} · ${nextUnread.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    filter: MangaLibraryFilter,
    preferences: DesktopAppPreferences,
    onFilterChange: (MangaLibraryFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = Ink.Surface, modifier = Modifier.width(320.dp).fillMaxHeight()) {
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
