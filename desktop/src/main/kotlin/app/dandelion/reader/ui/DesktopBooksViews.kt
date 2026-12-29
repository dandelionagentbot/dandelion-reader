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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import java.io.File
import kotlin.math.roundToInt

data class DesktopBookFilter(
    val query: String = "",
    val status: BookStatusFilter = BookStatusFilter.ALL,
    val downloadedOnly: Boolean = false,
    val author: String = "",
    val series: String = "",
    val tag: String = "",
) {
    val hasActive: Boolean
        get() = status != BookStatusFilter.ALL || downloadedOnly ||
            author.isNotBlank() || series.isNotBlank() || tag.isNotBlank()
}

fun filterAndSortBooks(
    all: List<LibraryBook>,
    destination: DesktopDestination,
    filter: DesktopBookFilter,
    prefs: DesktopAppPreferences,
    shelfBookIds: Set<String>? = null,
): List<LibraryBook> {
    val search = SearchQuery(filter.query)
    val base = all.filter { item ->
        val b = item.book
        val matchesDest = when (destination) {
            DesktopDestination.BOOKS_READING -> item.progress != null && item.progress.started && !item.progress.finished
            DesktopDestination.BOOKS_DOWNLOADED -> item.download?.state == DownloadEntity.READY
            else -> b.available
        }
        val matchesShelf = shelfBookIds == null || b.id in shelfBookIds
        val matchesHideNonPdf = !prefs.bookHideNonPdf || b.readable || item.download?.state == DownloadEntity.READY
        val matchesDownloaded = !filter.downloadedOnly || item.download?.state == DownloadEntity.READY
        val matchesStatus = when (filter.status) {
            BookStatusFilter.ALL -> true
            BookStatusFilter.READING -> item.progress != null && item.progress.started && !item.progress.finished
            BookStatusFilter.UNREAD -> item.progress == null || !item.progress.started
            BookStatusFilter.FINISHED -> item.progress?.finished == true
        }
        val matchesAuthor = filter.author.isBlank() || b.authors.any { it.equals(filter.author, ignoreCase = true) }
        val matchesSeries = filter.series.isBlank() || b.series.equals(filter.series, ignoreCase = true)
        val matchesTag = filter.tag.isBlank() || b.tags.any { it.equals(filter.tag, ignoreCase = true) }
        val matchesQuery = search.matches(b.searchText.ifBlank { normalizeSearch("${b.title} ${b.author} ${b.series}") })
        matchesDest && matchesShelf && matchesHideNonPdf && matchesDownloaded && matchesStatus &&
            matchesAuthor && matchesSeries && matchesTag && matchesQuery
    }

    val comparator: Comparator<LibraryBook> = when (prefs.bookSort) {
        BookSort.ALPHABETICAL -> compareBy { normalizeSearch(it.book.title) }
        BookSort.LAST_READ -> compareBy<LibraryBook> { it.progress?.lastRead ?: 0L }.thenBy { normalizeSearch(it.book.title) }
        BookSort.RECENTLY_ADDED -> compareBy<LibraryBook> { it.book.seenAt }.thenBy { normalizeSearch(it.book.title) }
        BookSort.AUTHOR -> compareBy<LibraryBook> { normalizeSearch(it.book.author) }.thenBy { normalizeSearch(it.book.title) }
        BookSort.SERIES -> compareBy<LibraryBook> { normalizeSearch(it.book.series.ifBlank { "zzz" }) }.thenBy { normalizeSearch(it.book.title) }
        BookSort.UNREAD_FIRST -> compareBy<LibraryBook> { if (it.progress?.started == true) 1 else 0 }.thenBy { normalizeSearch(it.book.title) }
    }
    return if (prefs.bookSortAscending) base.sortedWith(comparator) else base.sortedWith(comparator.reversed())
}

@Composable
fun DesktopBooksWorkspace(
    destination: DesktopDestination,
    allBooks: List<LibraryBook>,
    shelves: List<BookShelfEntity> = emptyList(),
    shelfCrossRefs: List<BookShelfCrossRef> = emptyList(),
    selectedShelfId: String? = null,
    localFolders: List<LocalFolderEntity> = emptyList(),
    folderSourceByBookId: Map<String, String> = emptyMap(),
    filter: DesktopBookFilter,
    preferences: DesktopAppPreferences,
    syncing: Boolean,
    syncError: String?,
    syncMessage: String? = null,
    downloadsDirLabel: String,
    showFilterInspector: Boolean,
    selectedBookId: String?,
    onSelectShelf: (String?) -> Unit = {},
    onDismissSyncMessage: () -> Unit = {},
    onFilterChange: (DesktopBookFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onSelectBook: (String?) -> Unit,
    onCloseFilterInspector: () -> Unit,
    onOpenBook: (LibraryBook) -> Unit,
    onExportBook: (LibraryBook) -> Unit = {},
    onDownloadBook: (BookEntity, BookFormat) -> Unit,
    onSwitchFormat: (BookEntity, BookFormat) -> Unit = onDownloadBook,
    onCancelDownload: (String) -> Unit,
    onRemoveDownload: (BookEntity) -> Unit,
    onMarkUnread: (String) -> Unit,
    onUpdateLocalMetadata: (String, String, List<String>, String, List<String>, String, String?) -> Unit,
    onRefreshLocalMetadata: (String) -> Unit = {},
    onImportPdf: () -> Unit,
    onAddLocalFolder: () -> Unit = {},
) {
    val effectiveShelfId = remember(shelves, selectedShelfId) { effectiveBookShelfId(shelves, selectedShelfId) }
    val selectedShelf = remember(shelves, effectiveShelfId) { effectiveShelfId?.let { id -> shelves.firstOrNull { it.id == id } } }
    val shelfLookup = remember(shelves, shelfCrossRefs) {
        val shelfById = shelves.associateBy { it.id }
        val byShelf = HashMap<String, MutableSet<String>>(shelves.size)
        val byBook = HashMap<String, MutableList<BookShelfEntity>>()
        for (ref in shelfCrossRefs) {
            val shelfEntity = shelfById[ref.shelfId] ?: continue
            byShelf.getOrPut(ref.shelfId) { HashSet() }.add(ref.bookId)
            byBook.getOrPut(ref.bookId) { ArrayList() }.add(shelfEntity)
        }
        val orderedByBook = byBook.mapValues { (_, list) ->
            list.distinctBy { it.id }.sortedWith(compareBy<BookShelfEntity> { it.sortOrder }.thenBy { normalizeSearch(it.name) })
        }
        byShelf to orderedByBook
    }
    val bookIdsByShelf = shelfLookup.first
    val shelvesByBookId = shelfLookup.second
    val activeShelfBookIds = remember(effectiveShelfId, bookIdsByShelf) {
        effectiveShelfId?.let { bookIdsByShelf[it] ?: emptySet() }
    }
    val visibleBooks = remember(allBooks, destination, filter, preferences.bookSort, preferences.bookSortAscending, preferences.bookHideNonPdf, activeShelfBookIds) {
        filterAndSortBooks(allBooks, destination, filter, preferences, activeShelfBookIds)
    }
    val selectedBook = remember(allBooks, selectedBookId) { allBooks.firstOrNull { it.book.id == selectedBookId } }
    val destinationBookIds = remember(allBooks, destination) {
        when (destination) {
            DesktopDestination.BOOKS_READING -> allBooks.filter { it.progress != null && it.progress.started && !it.progress.finished }
            DesktopDestination.BOOKS_DOWNLOADED -> allBooks.filter { it.download?.state == DownloadEntity.READY }
            else -> allBooks.filter { it.book.available }
        }.mapTo(HashSet()) { it.book.id }
    }
    val availableBookIds = remember(allBooks) { allBooks.filter { it.book.available }.mapTo(HashSet()) { it.book.id } }
    val shelfAvailableCounts = remember(shelves, bookIdsByShelf, availableBookIds) {
        shelves.associate { shelf -> shelf.id to (bookIdsByShelf[shelf.id]?.count { it in availableBookIds } ?: 0) }
    }

    val heading = when (destination) {
        DesktopDestination.BOOKS_READING -> t("Reading", "Leyendo")
        DesktopDestination.BOOKS_DOWNLOADED -> t("Downloaded", "Descargados")
        else -> t("Library", "Biblioteca")
    }

    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        // Fixed full-width top header — opening/closing right inspectors never shifts the title or search bar
        DesktopWorkspaceHeader(
            title = heading,
            trailingContent = {
                DesktopSearchBar(
                    value = filter.query,
                    onValueChange = { onFilterChange(filter.copy(query = it)) },
                    placeholder = t("Search your library", "Busca en tu biblioteca"),
                    modifier = Modifier.width(360.dp),
                )
            },
        )

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // Primary Books Canvas
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 28.dp, vertical = 16.dp),
            ) {
                if (shelves.isNotEmpty()) {
                    val lang = LocalAppLanguage.current
                    val shelfTabs = remember(shelves, bookIdsByShelf, destinationBookIds, lang) {
                        buildList {
                            add(DesktopUnderlineTab("all", tr("All", "Todos", lang), count = destinationBookIds.size))
                            shelves.forEach { shelf ->
                                val count = bookIdsByShelf[shelf.id]?.count { it in destinationBookIds } ?: 0
                                add(DesktopUnderlineTab(shelf.id, shelf.name, count = count))
                            }
                        }
                    }
                    DesktopUnderlineTabBar(
                        tabs = shelfTabs,
                        selectedKey = effectiveShelfId ?: "all",
                        onSelect = { key -> onSelectShelf(if (key == "all") null else key) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    )
                }

                if (syncing || filter.hasActive || destination == DesktopDestination.BOOKS_DOWNLOADED) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (destination == DesktopDestination.BOOKS_DOWNLOADED) {
                            Text(
                                text = downloadsDirLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (syncing) {
                            CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Accent, modifier = Modifier.size(14.dp))
                            Text(t("Refreshing…", "Actualizando…"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                        }
                        if (filter.hasActive) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { onFilterChange(DesktopBookFilter(query = filter.query)) }) {
                                Text(t("Clear filters", "Limpiar filtros"), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                if (syncError != null) {
                    Surface(
                        color = Ink.Surface,
                        border = BorderStroke(1.dp, Ink.Error.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Text(
                            text = syncError,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Error,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                } else if (!syncMessage.isNullOrBlank()) {
                    Surface(
                        color = Ink.Surface,
                        border = BorderStroke(0.75.dp, Ink.Accent.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Symbols.Folder, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = syncMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Text,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = onDismissSyncMessage, modifier = Modifier.size(24.dp)) {
                                Icon(Symbols.Close, t("Dismiss", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

            if (visibleBooks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Symbols.Library, null, tint = Ink.Muted.copy(alpha = 0.5f), modifier = Modifier.size(40.dp))
                        val isEmptyShelf = allBooks.isNotEmpty() && selectedShelf != null && filter.query.isBlank() && !filter.hasActive
                        Text(
                            text = when {
                                allBooks.isEmpty() -> t("Your bookshelf is quiet", "Tu estantería está tranquila")
                                isEmptyShelf -> t("This shelf is quiet", "Esta estantería está vacía")
                                else -> t("No matching books", "Ningún libro coincide")
                            },
                            style = MaterialTheme.typography.headlineMedium,
                            color = Ink.Text,
                        )
                        Text(
                            text = when {
                                allBooks.isEmpty() && localFolders.isNotEmpty() -> t(
                                    "No PDF or EPUB files found in your local folders yet. Click Refresh to rescan.",
                                    "Aún no se han encontrado archivos PDF ni EPUB en tus carpetas locales. Pulsa Actualizar para reescanear.",
                                )
                                allBooks.isEmpty() -> t(
                                    "Connect a Calibre-Web server, add a local folder, or import PDF/EPUB files from the left column.",
                                    "Conecta un servidor Calibre-Web, añade una carpeta local o importa archivos PDF/EPUB desde la columna izquierda.",
                                )
                                isEmptyShelf && destination == DesktopDestination.BOOKS_READING -> t(
                                    "No books in progress on \"${selectedShelf!!.name}\".",
                                    "No hay libros en curso en \"${selectedShelf!!.name}\".",
                                )
                                isEmptyShelf && destination == DesktopDestination.BOOKS_DOWNLOADED -> t(
                                    "No downloaded books on \"${selectedShelf!!.name}\" yet.",
                                    "Todavía no hay libros descargados en \"${selectedShelf!!.name}\".",
                                )
                                isEmptyShelf -> t(
                                    "No books are on \"${selectedShelf!!.name}\" yet.",
                                    "Todavía no hay libros en \"${selectedShelf!!.name}\".",
                                )
                                else -> t(
                                    "Try clearing your search or adjusting filters.",
                                    "Prueba a borrar la búsqueda o ajustar los filtros.",
                                )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                        )
                        if (allBooks.isEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = onAddLocalFolder,
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                ) {
                                    Icon(Symbols.FolderAdd, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(t("Add Local Folder", "Añadir carpeta local"))
                                }
                                OutlinedButton(
                                    onClick = onImportPdf,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Symbols.File, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(t("Import Local Book", "Importar libro local"))
                                }
                            }
                        } else if (isEmptyShelf) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { onSelectShelf(null) },
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(t("Show all books", "Mostrar todos los libros"))
                            }
                        }
                    }
                }
            } else if (preferences.bookGridColumns == 1) {
                // List view
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(visibleBooks, key = { it.book.id }) { item ->
                        DesktopBookListRow(
                            item = item,
                            selected = item.book.id == selectedBookId,
                            onSelect = { onSelectBook(item.book.id) },
                            onOpen = { onOpenBook(item) },
                        )
                    }
                }
            } else {
                val columns = if (preferences.bookGridColumns in 2..6) {
                    GridCells.Fixed(preferences.bookGridColumns)
                } else {
                    GridCells.FixedSize(size = 172.dp)
                }
                LazyVerticalGrid(
                    columns = columns,
                    horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.Start),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    items(visibleBooks, key = { it.book.id }) { item ->
                        DesktopBookGridCard(
                            item = item,
                            selected = item.book.id == selectedBookId,
                            onClick = { onSelectBook(item.book.id) },
                            onDoubleClick = { onOpenBook(item) },
                        )
                    }
                }
            }
        }

        // Right-hand Inspector: Filter & View Panel OR Book Detail Panel (resizable)
        if (showFilterInspector) {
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
            BooksFilterInspectorPanel(
                widthDp = filterWidthDp,
                allBooks = allBooks,
                shelves = shelves,
                shelfBookCounts = shelfAvailableCounts,
                selectedShelfId = effectiveShelfId,
                filter = filter,
                preferences = preferences,
                onSelectShelf = onSelectShelf,
                onFilterChange = onFilterChange,
                onUpdatePreferences = onUpdatePreferences,
                onClose = onCloseFilterInspector,
            )
        } else if (selectedBook != null) {
            var detailWidthDp by remember(preferences.bookDetailWidthDp) {
                mutableStateOf(preferences.effectiveBookDetailWidthDp.toFloat())
            }
            ResizablePanelDivider(
                currentWidthDp = detailWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_RIGHT_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_RIGHT_PANEL_DP.toFloat(),
                dragDirection = -1f,
                onWidthPreview = { detailWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(bookDetailWidthDp = committed) } },
            )
            BookDetailInspectorPanel(
                widthDp = detailWidthDp,
                item = selectedBook,
                shelves = shelvesByBookId[selectedBook.book.id].orEmpty(),
                folderSource = folderSourceByBookId[selectedBook.book.id],
                onOpen = { onOpenBook(selectedBook) },
                onExport = { onExportBook(selectedBook) },
                onDownload = { fmt -> onDownloadBook(selectedBook.book, fmt) },
                onSwitchFormat = { fmt -> onSwitchFormat(selectedBook.book, fmt) },
                onCancelDownload = { onCancelDownload(selectedBook.book.id) },
                onRemoveDownload = { onRemoveDownload(selectedBook.book) },
                onMarkUnread = { onMarkUnread(selectedBook.book.id) },
                onUpdateLocalMetadata = onUpdateLocalMetadata,
                onRefreshLocalMetadata = { onRefreshLocalMetadata(selectedBook.book.id) },
                onFilterByShelf = { shelfId -> onSelectShelf(shelfId) },
                onFilterByAuthor = { author -> onFilterChange(filter.copy(author = author)) },
                onFilterBySeries = { series -> onFilterChange(filter.copy(series = series)) },
                onFilterByTag = { tag -> onFilterChange(filter.copy(tag = tag)) },
                onClose = { onSelectBook(null) },
            )
        }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DesktopBookGridCard(
    item: LibraryBook,
    selected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
) {
    val book = item.book
    val progress = item.progress
    val downloaded = item.download?.state == DownloadEntity.READY
    val downloading = item.download?.active == true

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ink.Surface else Color.Transparent)
            .border(1.dp, if (selected) Ink.Accent.copy(alpha = 0.65f) else Color.Transparent, RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick)
            .padding(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(book, Modifier.fillMaxSize())
            // Flush architectural corner badge in top-right (zero floating circular pill)
            if (downloaded || downloading) {
                DesktopCoverCornerTag(
                    shape = RoundedCornerShape(topEnd = 6.dp, bottomStart = 6.dp),
                    containerColor = Color(0xCC0D1011),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    if (downloading) {
                        CircularProgressIndicator(
                            strokeWidth = 1.8.dp,
                            color = Ink.Accent,
                            modifier = Modifier.padding(1.dp).size(11.dp),
                        )
                    } else {
                        Icon(
                            Symbols.Downloaded,
                            contentDescription = t("Downloaded", "Descargado"),
                            tint = Ink.Accent,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
            // Subtle progress bar along bottom edge of cover
            if (progress != null && progress.started && progress.fraction > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.45f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.fraction.coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .background(Ink.Accent),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val localFallback = if (item.format == BookFormat.EPUB) t("Local EPUB", "EPUB local") else t("Local PDF", "PDF local")
        val cardSubtitle = book.author.ifBlank {
            book.publisher.ifBlank { if (book.isLocal) localFallback else "" }
        }
        if (cardSubtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = cardSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!book.readable && !downloaded) {
            Spacer(Modifier.height(2.dp))
            Text(t("Format unavailable", "Formato no disponible"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun DesktopBookListRow(
    item: LibraryBook,
    selected: Boolean,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
) {
    val book = item.book
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ink.Raised else Ink.Surface)
            .border(1.dp, if (selected) Ink.Accent.copy(alpha = 0.5f) else Ink.Line.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DesktopCoverArtwork(book, Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(4.dp)))
        Column(modifier = Modifier.weight(1f)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val localFallback = if (item.format == BookFormat.EPUB) t("Local EPUB", "EPUB local") else t("Local PDF", "PDF local")
            val rowSubtitle = book.author.ifBlank {
                book.publisher.ifBlank { if (book.isLocal) localFallback else "" }
            }
            if (rowSubtitle.isNotBlank()) {
                Text(rowSubtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (book.series.isNotBlank()) {
                Text(book.series, style = MaterialTheme.typography.labelSmall, color = Ink.Warm, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item.download?.state == DownloadEntity.READY) {
            Icon(Symbols.Downloaded, t("Downloaded", "Descargado"), tint = Ink.Accent, modifier = Modifier.size(16.dp))
        }
        OutlinedButton(onClick = onOpen, shape = RoundedCornerShape(8.dp), enabled = book.readable || item.download?.state == DownloadEntity.READY) {
            Text(if (item.progress?.started == true) t("Continue", "Continuar") else t("Read", "Leer"))
        }
    }
}

@Composable
private fun BookDetailInspectorPanel(
    widthDp: Float,
    item: LibraryBook,
    shelves: List<BookShelfEntity> = emptyList(),
    folderSource: String? = null,
    onOpen: () -> Unit,
    onExport: () -> Unit,
    onDownload: (BookFormat) -> Unit,
    onSwitchFormat: (BookFormat) -> Unit,
    onCancelDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onMarkUnread: () -> Unit,
    onUpdateLocalMetadata: (String, String, List<String>, String, List<String>, String, String?) -> Unit,
    onRefreshLocalMetadata: () -> Unit,
    onFilterByShelf: (String) -> Unit = {},
    onFilterByAuthor: (String) -> Unit,
    onFilterBySeries: (String) -> Unit,
    onFilterByTag: (String) -> Unit,
    onClose: () -> Unit,
) {
    val book = item.book
    val dl = item.download
    val downloaded = dl?.state == DownloadEntity.READY
    val downloading = dl?.active == true
    val availableFormats = book.downloadFormats
    val activeFormat = if (downloaded) item.format else book.defaultFormat
    var editingMeta by remember(book.id) { mutableStateOf(false) }

    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Book details", "Detalles del libro"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DesktopCoverArtwork(book, Modifier.size(92.dp, 134.dp).clip(RoundedCornerShape(6.dp)))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(book.title, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                    val primaryAuthor = book.authors.firstOrNull()?.takeIf { it.isNotBlank() }
                    if (book.author.isNotBlank()) {
                        Text(
                            book.author,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (primaryAuthor != null) Ink.Accent else Ink.Muted,
                            modifier = if (primaryAuthor != null) {
                                Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onFilterByAuthor(primaryAuthor) }
                            } else Modifier,
                        )
                    }
                    if (book.series.isNotBlank()) {
                        Text(
                            book.series,
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Warm,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onFilterBySeries(book.series) },
                        )
                    }
                    val pubYear = LocalBookMetadataExtractor.formatPublicationYear(book.publishedAt, book.seenAt)
                    val metaBits = buildList {
                        if (book.publisher.isNotBlank()) add(book.publisher)
                        if (pubYear != null && !book.publisher.contains(pubYear)) add(pubYear)
                        if (book.language.isNotBlank()) add(book.language.uppercase(java.util.Locale.ROOT))
                        if (book.isbn.isNotBlank()) add("ISBN ${book.isbn}")
                    }
                    if (metaBits.isNotEmpty()) {
                        Text(
                            metaBits.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!folderSource.isNullOrBlank()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Symbols.Folder, null, tint = Ink.Muted, modifier = Modifier.size(13.dp))
                            Text(
                                folderSource,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val sizeBytes = activeFormat.bytes(book)
                    if (book.formats.isNotEmpty() || sizeBytes > 0L) {
                        Row(
                            Modifier.padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            book.formats.take(4).forEachIndexed { idx, fmt ->
                                val supported = fmt.equals("PDF", ignoreCase = true) || fmt.equals("EPUB", ignoreCase = true)
                                if (idx > 0) Text("·", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                Text(
                                    fmt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (supported) Ink.Accent else Ink.Muted,
                                )
                            }
                            if (sizeBytes > 0L) {
                                if (book.formats.isNotEmpty()) Text("·", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                Text(formatBytes(sizeBytes), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                            }
                        }
                    }
                }
            }

            // Primary action button(s)
            if (downloaded) {
                Button(
                    onClick = onOpen,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Symbols.Book, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (item.progress?.started == true) {
                            if (activeFormat == BookFormat.EPUB) {
                                t("Continue reading (${(item.progress.fraction * 100f).roundToInt()}%)", "Seguir leyendo (${(item.progress.fraction * 100f).roundToInt()}%)")
                            } else {
                                t("Continue reading (p. ${item.progress.page + 1})", "Seguir leyendo (pág. ${item.progress.page + 1})")
                            }
                        } else {
                            t("Read ${activeFormat.name}", "Leer ${activeFormat.name}")
                        },
                    )
                }
            } else if (downloading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val pct = if (dl.total > 0L) (dl.bytes.toFloat() / dl.total).coerceIn(0f, 1f) else null
                    if (pct != null) LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth(), color = Ink.Accent)
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Ink.Accent)
                    OutlinedButton(onClick = onCancelDownload, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(t("Cancel download", "Cancelar descarga"))
                    }
                }
            } else if (book.readable && availableFormats.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    availableFormats.forEach { fmt ->
                        val sz = fmt.bytes(book).takeIf { it > 0L }?.let { " · ${formatBytes(it)}" }.orEmpty()
                        Button(
                            onClick = { onDownload(fmt) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Icon(Symbols.Download, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("${fmt.name}$sz", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            } else if (book.readable) {
                val onlyFmt = availableFormats.firstOrNull() ?: activeFormat
                val sz = onlyFmt.bytes(book).takeIf { it > 0L }?.let { " · ${formatBytes(it)}" }.orEmpty()
                Button(
                    onClick = { onDownload(onlyFmt) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Symbols.Download, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("${onlyFmt.name}$sz")
                }
            } else {
                Text(
                    t("PDF/EPUB unavailable on server", "PDF/EPUB no disponible en el servidor"),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                )
            }

            if (dl?.error != null) {
                Text(dl.error, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
            }

            // Clean flat secondary actions (matching Android ActionRow — no boxed pill per button)
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            Column {
                if (downloaded && !book.isLocal) {
                    val alternateFormat = availableFormats.firstOrNull { it != activeFormat }
                    if (alternateFormat != null) {
                        DesktopActionRow(
                            t("Switch to ${alternateFormat.name}", "Cambiar a ${alternateFormat.name}"),
                            Symbols.Download,
                            subtitle = alternateFormat.bytes(book).takeIf { it > 0L }?.let(::formatBytes),
                        ) { onSwitchFormat(alternateFormat) }
                    }
                }
                if (downloaded && dl?.path != null) {
                    DesktopActionRow(
                        if (activeFormat == BookFormat.EPUB) t("Export EPUB", "Exportar EPUB") else t("Export PDF", "Exportar PDF"),
                        Symbols.Export,
                        subtitle = t("With annotations or raw file", "Con anotaciones o archivo original"),
                    ) {
                        onExport()
                    }
                    DesktopActionRow(t("Show in folder", "Mostrar en carpeta"), Symbols.File, subtitle = File(dl.path).name) {
                        WindowsPlatform.openInFileManager(File(dl.path))
                    }
                }
                if (item.progress != null) {
                    DesktopActionRow(t("Mark unread", "Marcar como no leído"), Symbols.Restart) { onMarkUnread() }
                }
                if (book.isLocal) {
                    DesktopActionRow(t("Edit details", "Editar detalles"), Symbols.Edit) { editingMeta = true }
                    DesktopActionRow(t("Refresh metadata", "Actualizar metadatos"), Symbols.Refresh) { onRefreshLocalMetadata() }
                }
                if (downloaded) {
                    DesktopActionRow(
                        if (book.isLocal) t("Remove from library", "Quitar de la biblioteca") else t("Remove download", "Eliminar descarga"),
                        Symbols.Delete,
                        tint = Ink.Error,
                    ) {
                        onRemoveDownload()
                    }
                }
            }

            if (shelves.isNotEmpty()) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                Text(t("Shelves", "Estanterías"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    shelves.forEachIndexed { idx, shelf ->
                        if (idx > 0) Text("·", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        Text(
                            shelf.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Accent,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onFilterByShelf(shelf.id) },
                        )
                    }
                }
            }

            if (book.tags.isNotEmpty()) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                Text(t("Tags", "Etiquetas"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    book.tags.forEachIndexed { idx, tag ->
                        if (idx > 0) Text("·", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        Text(
                            tag,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Text,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onFilterByTag(tag) },
                        )
                    }
                }
            }

            if (book.description.isNotBlank()) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                Text(t("Description", "Descripción"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                Text(book.description, style = MaterialTheme.typography.bodySmall, color = Ink.Text.copy(alpha = 0.88f))
            }
        }
    }

    if (editingMeta) {
        var title by remember { mutableStateOf(book.title) }
        var authors by remember { mutableStateOf(book.author) }
        var publisher by remember { mutableStateOf(book.publisher) }
        var series by remember { mutableStateOf(book.series) }
        var tags by remember { mutableStateOf(book.tags.joinToString(", ")) }
        var desc by remember { mutableStateOf(book.description) }
        AlertDialog(
            onDismissRequest = { editingMeta = false },
            containerColor = Ink.Surface,
            title = { Text(t("Edit Local Book Metadata", "Editar metadatos del libro local")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.width(380.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text(t("Title", "Título")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(authors, { authors = it }, label = { Text(t("Authors (comma-separated)", "Autores (separados por comas)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(publisher, { publisher = it }, label = { Text(t("Publisher / Venue", "Editorial / Publicación")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(series, { series = it }, label = { Text(t("Series", "Serie")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(tags, { tags = it }, label = { Text(t("Tags (comma-separated)", "Etiquetas (separadas por comas)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(desc, { desc = it }, label = { Text(t("Abstract / Description", "Resumen / Descripción")) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateLocalMetadata(
                            book.id,
                            title.trim().ifBlank { book.title },
                            authors.split(',').map(String::trim).filter(String::isNotBlank),
                            series.trim(),
                            tags.split(',').map(String::trim).filter(String::isNotBlank),
                            desc.trim(),
                            publisher.trim(),
                        )
                        editingMeta = false
                    },
                ) { Text(t("Save", "Guardar")) }
            },
            dismissButton = { TextButton(onClick = { editingMeta = false }) { Text(t("Cancel", "Cancelar")) } },
        )
    }
}

@Composable
private fun BooksFilterInspectorPanel(
    widthDp: Float,
    allBooks: List<LibraryBook>,
    shelves: List<BookShelfEntity> = emptyList(),
    shelfBookCounts: Map<String, Int> = emptyMap(),
    selectedShelfId: String? = null,
    filter: DesktopBookFilter,
    preferences: DesktopAppPreferences,
    onSelectShelf: (String?) -> Unit = {},
    onFilterChange: (DesktopBookFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onClose: () -> Unit,
) {
    val authors = remember(allBooks) { allBooks.flatMap { it.book.authors }.distinct().sorted().take(12) }
    val series = remember(allBooks) { allBooks.map { it.book.series }.filter(String::isNotBlank).distinct().sorted().take(12) }
    val tags = remember(allBooks) { allBooks.flatMap { it.book.tags }.distinct().sorted().take(16) }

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

            DesktopSectionLabel(t("Layout", "Diseño"), topPadding = 14.dp)
            CleanSegmentedTray(
                options = listOf(0, 1, 3, 4, 5, 6),
                selected = preferences.bookGridColumns,
                labelOf = {
                    when (it) {
                        0 -> tr("Auto", "Auto", lang)
                        1 -> tr("List", "Lista", lang)
                        else -> "$it"
                    }
                },
                onSelect = { cols -> onUpdatePreferences { it.copy(bookGridColumns = cols) } },
                modifier = Modifier.fillMaxWidth(),
            )

            DesktopSectionLabel(t("Sort by", "Ordenar por"))
            BookSort.entries.forEach { s ->
                val active = preferences.bookSort == s
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (active) onUpdatePreferences { it.copy(bookSortAscending = !it.bookSortAscending) }
                            else onUpdatePreferences { it.copy(bookSort = s) }
                        }
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(s.localizedLabel(), style = MaterialTheme.typography.bodyMedium, color = if (active) Ink.Accent else Ink.Text)
                    if (active) {
                        Text(if (preferences.bookSortAscending) t("Asc ↑", "Asc. ↑") else t("Desc ↓", "Desc. ↓"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                    }
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
            }

            DesktopSectionLabel(t("Status", "Estado"))
            CleanSegmentedTray(
                options = BookStatusFilter.entries,
                selected = filter.status,
                labelOf = { SharedLabels.bookStatusFilter(it.name, lang) },
                onSelect = { st -> onFilterChange(filter.copy(status = st)) },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Downloaded only", "Solo descargados"), style = MaterialTheme.typography.bodyMedium)
                Switch(filter.downloadedOnly, { onFilterChange(filter.copy(downloadedOnly = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Hide unsupported formats", "Ocultar formatos incompatibles"), style = MaterialTheme.typography.bodyMedium)
                Switch(preferences.bookHideNonPdf, { v -> onUpdatePreferences { it.copy(bookHideNonPdf = v) } })
            }

            if (shelves.isNotEmpty()) {
                DesktopSectionLabel(t("Shelf", "Estantería"))
                shelves.forEach { shelf ->
                    val active = selectedShelfId == shelf.id
                    val count = shelfBookCounts[shelf.id] ?: 0
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onSelectShelf(if (active) null else shelf.id) }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            shelf.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (active) Ink.Accent else Ink.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted,
                            modifier = Modifier.padding(end = if (active) 6.dp else 0.dp),
                        )
                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                    }
                }
            }

            if (authors.isNotEmpty()) {
                DesktopSectionLabel(t("Author", "Autor"))
                authors.forEach { a ->
                    val active = filter.author == a
                    Row(
                        Modifier.fillMaxWidth().clickable { onFilterChange(filter.copy(author = if (active) "" else a)) }.padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(a, style = MaterialTheme.typography.bodySmall, color = if (active) Ink.Accent else Ink.Text)
                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                    }
                }
            }
            if (series.isNotEmpty()) {
                DesktopSectionLabel(t("Series", "Serie"))
                series.forEach { s ->
                    val active = filter.series == s
                    Row(
                        Modifier.fillMaxWidth().clickable { onFilterChange(filter.copy(series = if (active) "" else s)) }.padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(s, style = MaterialTheme.typography.bodySmall, color = if (active) Ink.Accent else Ink.Text)
                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                    }
                }
            }
            if (tags.isNotEmpty()) {
                DesktopSectionLabel(t("Tag", "Etiqueta"))
                tags.forEach { tag ->
                    val active = filter.tag == tag
                    Row(
                        Modifier.fillMaxWidth().clickable { onFilterChange(filter.copy(tag = if (active) "" else tag)) }.padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tag, style = MaterialTheme.typography.bodySmall, color = if (active) Ink.Accent else Ink.Text)
                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                    }
                }
            }

            if (filter.hasActive || selectedShelfId != null || preferences.bookHideNonPdf) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        onFilterChange(DesktopBookFilter(query = filter.query))
                        onSelectShelf(null)
                        onUpdatePreferences { it.copy(bookHideNonPdf = false) }
                    },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text(t("Reset all filters", "Restablecer todos los filtros"), color = Ink.Error, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

enum class DesktopShelfmarkReleaseSort(val label: String) {
    PDF_FIRST("PDF first"),
    SEEDERS("Most seeders"),
    SIZE_ASC("Smallest"),
    SIZE_DESC("Largest"),
}

@Composable
@ReadOnlyComposable
fun DesktopShelfmarkReleaseSort.localizedLabel(): String =
    SharedLabels.shelfmarkReleaseSort(name, LocalAppLanguage.current)

data class DesktopShelfmarkSearchUi(
    val query: String = "",
    val sort: String = "relevance",
    val books: List<ShelfmarkBook> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val totalFound: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val hasSearched: Boolean = false,
)

data class DesktopShelfmarkRecoveryContext(
    val failedSource: String?,
    val failedIndexer: String?,
    val failedMessage: String?,
    val failedDownloadId: String,
)

data class DesktopShelfmarkReleasesUi(
    val book: ShelfmarkBook,
    val selectedSource: String? = null,
    val releases: List<ShelfmarkRelease> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val expandedSearch: Boolean = false,
    val formatFilter: String = ALL_FILTER,
    val indexerFilter: String = ALL_FILTER,
    val releaseSort: DesktopShelfmarkReleaseSort = DesktopShelfmarkReleaseSort.PDF_FIRST,
    val queueingReleaseId: String? = null,
    val recovery: DesktopShelfmarkRecoveryContext? = null,
) {
    val availableFormats: List<String>
        get() {
            val counts = releases
                .map { it.displayFormat.ifBlank { "OTHER" } }
                .groupingBy { it }
                .eachCount()
            return counts.keys.sortedWith(
                compareBy<String>(
                    {
                        when (it) {
                            "PDF" -> 0
                            "EPUB" -> 1
                            "AZW3" -> 2
                            "MOBI" -> 3
                            else -> 4
                        }
                    },
                    { -(counts[it] ?: 0) },
                    { it },
                ),
            )
        }

    val availableIndexers: List<String>
        get() = releases
            .filter { release ->
                formatFilter == ALL_FILTER ||
                    release.displayFormat.ifBlank { "OTHER" }.equals(formatFilter, ignoreCase = true)
            }
            .mapNotNull { it.indexer?.takeIf { idx -> idx.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key }

    val filteredReleases: List<ShelfmarkRelease>
        get() {
            val base = releases.filter { release ->
                val fmtOk = formatFilter == ALL_FILTER ||
                    release.displayFormat.ifBlank { "OTHER" }.equals(formatFilter, ignoreCase = true)
                val idxOk = indexerFilter == ALL_FILTER ||
                    release.indexer.equals(indexerFilter, ignoreCase = true)
                fmtOk && idxOk
            }
            return when (releaseSort) {
                DesktopShelfmarkReleaseSort.PDF_FIRST -> base.sortedWith(
                    compareBy<ShelfmarkRelease> { if (it.isPdf) 0 else 1 }
                        .thenByDescending { it.seeders ?: -1 },
                )
                DesktopShelfmarkReleaseSort.SEEDERS -> base.sortedWith(
                    compareByDescending<ShelfmarkRelease> { it.seeders ?: -1 }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
                DesktopShelfmarkReleaseSort.SIZE_ASC -> base.sortedWith(
                    compareBy<ShelfmarkRelease> { it.sizeBytes ?: Long.MAX_VALUE }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
                DesktopShelfmarkReleaseSort.SIZE_DESC -> base.sortedWith(
                    compareByDescending<ShelfmarkRelease> { it.sizeBytes ?: -1L }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
            }
        }

    companion object {
        const val ALL_FILTER = "__ALL__"
    }
}

@Composable
fun DesktopShelfmarkWorkspace(
    connected: Boolean,
    libraryBooks: List<LibraryBook>,
    librarySyncing: Boolean,
    config: ShelfmarkConfig?,
    status: ShelfmarkStatusSnapshot,
    statusError: String?,
    sources: List<ShelfmarkReleaseSource>,
    searchUi: DesktopShelfmarkSearchUi,
    releasesUi: DesktopShelfmarkReleasesUi?,
    activityPanelOpen: Boolean,
    recentQueries: List<String>,
    query: String,
    preferences: DesktopAppPreferences,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSelectSort: (String) -> Unit,
    onLoadMore: () -> Unit,
    onRemoveRecentQuery: (String) -> Unit,
    onClearRecentQueries: () -> Unit,
    onSelectBook: (ShelfmarkBook) -> Unit,
    onCloseReleases: () -> Unit,
    onSelectReleaseSource: (String) -> Unit,
    onReloadReleases: () -> Unit,
    onExpandReleaseSearch: () -> Unit,
    onFormatFilterChange: (String) -> Unit,
    onIndexerFilterChange: (String) -> Unit,
    onReleaseSortChange: (DesktopShelfmarkReleaseSort) -> Unit,
    onQueueRelease: (ShelfmarkBook, ShelfmarkRelease) -> Unit,
    onOpenActivityPanel: () -> Unit,
    onCloseActivityPanel: () -> Unit,
    onRefreshStatus: () -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onDismissActivity: (String) -> Unit,
    onClearFinishedActivity: () -> Unit,
    onTryAnotherRelease: (ShelfmarkDownloadItem) -> Unit,
    onRefreshLibrary: () -> Unit,
    onOpenInLibrary: (LibraryBook) -> Unit,
    onOpenServers: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    val sortOptions = config?.sortOptions ?: ShelfmarkConfig.defaultSortOptions

    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        // Fixed full-width top header — clicking any book result or Activity never shifts Browse or the search bar
        DesktopWorkspaceHeader(
            title = t("Browse", "Explorar"),
            leadingContent = if (connected) {
                {
                    IconButton(onClick = onOpenActivityPanel, modifier = Modifier.size(34.dp)) {
                        Box {
                            Icon(
                                Symbols.Download,
                                t("Shelfmark activity", "Actividad de Shelfmark"),
                                tint = when {
                                    status.errorCount > 0 -> Ink.Error
                                    status.activeCount > 0 -> Ink.Warm
                                    activityPanelOpen -> Ink.Accent
                                    else -> Ink.Muted
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            val dotColor = when {
                                status.errorCount > 0 -> Ink.Error
                                status.activeCount > 0 -> Ink.Warm
                                status.completed.isNotEmpty() -> Ink.Accent
                                else -> null
                            }
                            if (dotColor != null) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 3.dp, y = (-2).dp)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                            }
                        }
                    }
                }
            } else null,
            trailingContent = {
                DesktopSearchBar(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = t("Search books via Shelfmark…", "Buscar libros en Shelfmark…"),
                    onSubmit = { onSearch(query) },
                    submitEnabled = connected && query.isNotBlank(),
                    submitBusy = searchUi.loading,
                    onClear = onClearSearch,
                    modifier = Modifier.width(380.dp),
                )
            },
        )

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 16.dp)) {
                if (!connected) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Symbols.Browse, null, tint = Ink.Muted.copy(alpha = 0.5f), modifier = Modifier.size(38.dp))
                        Text(t("Connect Shelfmark", "Conectar Shelfmark"), style = MaterialTheme.typography.headlineMedium)
                        Text(
                            t(
                                "Search metadata providers, pick PDF/EPUB releases across Prowlarr, LibGen, Soulseek, or IRC, and track ingest into Calibre-Web.",
                                "Busca en proveedores de metadatos, elige versiones en PDF o EPUB en Prowlarr, LibGen, Soulseek o IRC y sigue su importación en Calibre-Web.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = onOpenServers,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                        ) {
                            Text(t("Configure Shelfmark Server", "Configurar servidor Shelfmark"))
                        }
                    }
                }
            } else {
                // Activity status strips matching Android
                val showCompletedSummary = !searchUi.hasSearched && status.errorCount == 0 && status.activeCount == 0 && status.completed.isNotEmpty()
                if (status.errorCount > 0 || status.activeCount > 0 || showCompletedSummary || statusError != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (status.errorCount > 0) {
                            val primary = status.errors.first()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onOpenActivityPanel)
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.width(2.5.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Error))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        if (status.errorCount == 1) t("Download failed · ${primary.title}", "Error de descarga · ${primary.title}")
                                        else t("${status.errorCount} downloads failed · ${primary.title}", "${status.errorCount} descargas fallidas · ${primary.title}"),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Ink.Error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        primary.statusMessage ?: t("Download failed. Try another source or provider.", "Error de descarga. Prueba con otra fuente o proveedor."),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Ink.Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(onClick = { onTryAnotherRelease(primary) }) {
                                    Text(t("Try another release", "Probar otra versión"), color = Ink.Accent)
                                }
                            }
                        }
                        if (status.activeCount > 0) {
                            val current = status.active.first()
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onOpenActivityPanel)
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        if (status.activeCount == 1) "${current.bucket.localizedLabel()} · ${current.title}"
                                        else t("${status.activeCount} downloading · ${current.title}", "${status.activeCount} descargando · ${current.title}"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Ink.Text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    current.progress?.let { p ->
                                        Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(t("Activity", "Actividad"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                }
                                val prog = current.progress
                                if (prog != null && prog > 0f) {
                                    LinearProgressIndicator(
                                        progress = { prog },
                                        modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                                        color = Ink.Warm,
                                        trackColor = Ink.Line.copy(alpha = 0.5f),
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                                        color = Ink.Warm,
                                        trackColor = Ink.Line.copy(alpha = 0.5f),
                                    )
                                }
                            }
                        } else if (showCompletedSummary) {
                            Row(
                                Modifier.fillMaxWidth().clickable(onClick = onOpenActivityPanel).padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Symbols.Check, null, Modifier.size(14.dp), tint = Ink.Accent)
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    if (status.completed.size == 1) t("1 book downloaded", "1 libro descargado")
                                    else t("${status.completed.size} books downloaded", "${status.completed.size} libros descargados"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Muted,
                                )
                            }
                        }
                        if (statusError != null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Symbols.CloudOff, null, Modifier.size(14.dp), tint = Ink.Muted)
                                Spacer(Modifier.width(8.dp))
                                Text(statusError, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                TextButton(onClick = onRefreshStatus) { Text(t("Retry", "Reintentar")) }
                            }
                        }
                    }
                }

                // Sort underline tabs + result count once searched
                if (searchUi.hasSearched) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            DesktopUnderlineTabBar(
                                tabs = sortOptions.map { option ->
                                    DesktopUnderlineTab(
                                        key = option.value,
                                        label = SharedLabels.shelfmarkSortOption(option.value, option.label, lang),
                                    )
                                },
                                selectedKey = searchUi.sort,
                                onSelect = onSelectSort,
                                showDivider = false,
                                modifier = Modifier.weight(1f),
                            )
                            if (!searchUi.loading && searchUi.totalFound > 0) {
                                Text(
                                    t("${searchUi.totalFound} found", "${searchUi.totalFound} encontrados"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Muted,
                                )
                            }
                        }
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
                    }
                }

                when {
                    !searchUi.hasSearched -> {
                        if (recentQueries.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth().widthIn(max = 560.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        t("Recent searches", "Búsquedas recientes"),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Ink.Muted,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = onClearRecentQueries) {
                                        Text(t("Clear", "Borrar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                    }
                                }
                                recentQueries.forEachIndexed { idx, q ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onSearch(q) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Symbols.Search, null, Modifier.size(15.dp), tint = Ink.Muted)
                                        Spacer(Modifier.width(10.dp))
                                        Text(q, style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        IconButton(onClick = { onRemoveRecentQuery(q) }, modifier = Modifier.size(28.dp)) {
                                            Icon(Symbols.Close, t("Remove recent search", "Quitar búsqueda reciente"), Modifier.size(14.dp), tint = Ink.Muted)
                                        }
                                    }
                                    if (idx < recentQueries.lastIndex) {
                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.widthIn(max = 460.dp),
                                ) {
                                    Text(t("Search for a book", "Busca un libro"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                    Text(
                                        t(
                                            "Find titles by name, author, or ISBN and pick native PDF or EPUB releases from your configured Shelfmark providers.",
                                            "Encuentra títulos por nombre, autor o ISBN y elige versiones en PDF o EPUB de tus proveedores configurados en Shelfmark.",
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Ink.Muted,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }

                    searchUi.loading && searchUi.books.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(28.dp), color = Ink.Accent, strokeWidth = 2.4.dp)
                                Text(t("Searching Shelfmark…", "Buscando en Shelfmark…"), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                            }
                        }
                    }

                    searchUi.error != null && searchUi.books.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(t("Search failed", "Error en la búsqueda"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                Text(searchUi.error, style = MaterialTheme.typography.bodyMedium, color = Ink.Error, textAlign = TextAlign.Center)
                                OutlinedButton(onClick = { onSearch(searchUi.query.ifBlank { query }) }) {
                                    Text(t("Try again", "Reintentar"), color = Ink.Accent)
                                }
                            }
                        }
                    }

                    searchUi.books.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(t("No books found", "No se han encontrado libros"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                Text(t("Try a different title, author, or ISBN.", "Prueba con otro título, autor o ISBN."), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                            }
                        }
                    }

                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.FixedSize(size = 172.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.Start),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                            contentPadding = PaddingValues(bottom = 28.dp),
                        ) {
                            items(searchUi.books, key = { it.stableKey }) { book ->
                                val match = remember(book, libraryBooks) { findMatchingLibraryBook(book.title, book.authors, libraryBooks) }
                                val downloadItem = remember(status.items, book.title, book.provider, book.providerId) {
                                    status.items.firstOrNull { item ->
                                        (!item.providerId.isNullOrBlank() && item.providerId == book.providerId &&
                                            (item.provider.isNullOrBlank() || item.provider.equals(book.provider, ignoreCase = true))) ||
                                            item.title.equals(book.title, ignoreCase = true)
                                    }
                                }
                                val selected = releasesUi?.book?.stableKey == book.stableKey
                                DesktopShelfmarkBookTile(
                                    book = book,
                                    inLibrary = match != null,
                                    downloadItem = downloadItem,
                                    selected = selected,
                                    onClick = { onSelectBook(book) },
                                )
                            }
                            if (searchUi.hasMore) {
                                item(key = "load_more", span = { GridItemSpan(maxLineSpan) }) {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        if (searchUi.loadingMore) {
                                            CircularProgressIndicator(Modifier.size(22.dp), color = Ink.Accent, strokeWidth = 2.dp)
                                        } else {
                                            OutlinedButton(onClick = onLoadMore) {
                                                Text(t("Load more results", "Cargar más resultados"), color = Ink.Accent)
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

        // Right-hand Resizable Inspector: Releases OR Activity
        if (releasesUi != null || activityPanelOpen) {
            var panelWidthDp by remember(preferences.shelfmarkPanelWidthDp) {
                mutableStateOf(preferences.effectiveShelfmarkPanelWidthDp.toFloat())
            }
            ResizablePanelDivider(
                currentWidthDp = panelWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_RIGHT_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_RIGHT_PANEL_DP.toFloat(),
                dragDirection = -1f,
                onWidthPreview = { panelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(shelfmarkPanelWidthDp = committed) } },
            )
            if (activityPanelOpen) {
                ShelfmarkActivityInspectorPanel(
                    widthDp = panelWidthDp,
                    status = status,
                    statusError = statusError,
                    libraryBooks = libraryBooks,
                    librarySyncing = librarySyncing,
                    onRefreshStatus = onRefreshStatus,
                    onClearFinished = onClearFinishedActivity,
                    onTryAnother = onTryAnotherRelease,
                    onRetry = onRetryDownload,
                    onCancel = onCancelDownload,
                    onDismiss = onDismissActivity,
                    onOpenInLibrary = onOpenInLibrary,
                    onRefreshLibrary = onRefreshLibrary,
                    onClose = onCloseActivityPanel,
                )
            } else if (releasesUi != null) {
                ShelfmarkReleasesInspectorPanel(
                    widthDp = panelWidthDp,
                    ui = releasesUi,
                    sources = sources,
                    status = status,
                    libraryBooks = libraryBooks,
                    onSelectSource = onSelectReleaseSource,
                    onReload = onReloadReleases,
                    onExpandSearch = onExpandReleaseSearch,
                    onSelectFormat = onFormatFilterChange,
                    onSelectIndexer = onIndexerFilterChange,
                    onSelectSort = onReleaseSortChange,
                    onQueueRelease = { rel -> onQueueRelease(releasesUi.book, rel) },
                    onRetryDownload = onRetryDownload,
                    onOpenInLibrary = onOpenInLibrary,
                    onOpenActivity = onOpenActivityPanel,
                    onClose = onCloseReleases,
                )
            }
        }
        }
    }
}

@Composable
private fun DesktopShelfmarkBookTile(
    book: ShelfmarkBook,
    inLibrary: Boolean,
    downloadItem: ShelfmarkDownloadItem?,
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
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(book, Modifier.fillMaxSize())
            if (inLibrary) {
                DesktopCoverCornerTag(
                    shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Text(
                        t("In library", "En la biblioteca"),
                        color = Ink.Accent,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            if (downloadItem != null) {
                val badgeColor = when {
                    downloadItem.bucket == ShelfmarkQueueBucket.ERROR -> Ink.Error
                    downloadItem.bucket.isActive -> Ink.Warm
                    downloadItem.bucket == ShelfmarkQueueBucket.COMPLETE -> Ink.Accent
                    else -> Ink.Muted
                }
                val icon = when {
                    downloadItem.bucket == ShelfmarkQueueBucket.ERROR -> Symbols.Close
                    downloadItem.bucket == ShelfmarkQueueBucket.COMPLETE -> Symbols.Check
                    else -> Symbols.Download
                }
                DesktopCoverCornerTag(
                    shape = RoundedCornerShape(topEnd = 6.dp, bottomStart = 6.dp),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(icon, downloadItem.bucket.localizedLabel(), Modifier.size(12.dp), tint = badgeColor)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            book.title,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (book.authorText.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                book.authorText,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val metaLine = listOfNotNull(
            book.publishYear?.toString(),
            book.ratingLabel?.substringBefore(" ")?.let { "★ $it" },
        ).joinToString(" · ")
        if (metaLine.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                metaLine,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Accent.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ShelfmarkReleasesInspectorPanel(
    widthDp: Float,
    ui: DesktopShelfmarkReleasesUi,
    sources: List<ShelfmarkReleaseSource>,
    status: ShelfmarkStatusSnapshot,
    libraryBooks: List<LibraryBook>,
    onSelectSource: (String) -> Unit,
    onReload: () -> Unit,
    onExpandSearch: () -> Unit,
    onSelectFormat: (String) -> Unit,
    onSelectIndexer: (String) -> Unit,
    onSelectSort: (DesktopShelfmarkReleaseSort) -> Unit,
    onQueueRelease: (ShelfmarkRelease) -> Unit,
    onRetryDownload: (String) -> Unit,
    onOpenInLibrary: (LibraryBook) -> Unit,
    onOpenActivity: () -> Unit,
    onClose: () -> Unit,
) {
    var showSynopsis by remember(ui.book.stableKey) { mutableStateOf(false) }
    val matchedLibraryBook = remember(libraryBooks, ui.book.title, ui.book.authors) {
        findMatchingLibraryBook(ui.book.title, ui.book.authors, libraryBooks)
    }
    val activeSourceDisplay = sources.firstOrNull { it.name == ui.selectedSource }?.displayName
        ?: ui.selectedSource.orEmpty()
    val filtered = remember(ui.releases, ui.formatFilter, ui.indexerFilter, ui.releaseSort) { ui.filteredReleases }
    val formats = remember(ui.releases) { ui.availableFormats }
    val indexers = remember(ui.releases, ui.formatFilter) { ui.availableIndexers }

    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            item(key = "top_bar") {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).height(32.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        t("RELEASES", "VERSIONES"),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = Ink.Muted,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (status.activeCount > 0 || status.errorCount > 0) {
                            TextButton(
                                onClick = onOpenActivity,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    if (status.errorCount > 0) t("${status.errorCount} failed", "${status.errorCount} con error")
                                    else t("${status.activeCount} active", "${status.activeCount} activas"),
                                    color = if (status.errorCount > 0) Ink.Error else Ink.Warm,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        IconButton(onClick = onReload, enabled = !ui.loading, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Refresh, t("Refresh releases", "Actualizar versiones"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            item(key = "book_header") {
                Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                        DesktopCoverArtwork(ui.book, Modifier.size(72.dp, 106.dp).clip(RoundedCornerShape(6.dp)))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                ui.book.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = Ink.Text,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (ui.book.authorText.isNotBlank()) {
                                Text(
                                    ui.book.authorText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ui.book.seriesLabel?.let { series ->
                                Text(series, style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                            }
                            val chips = listOfNotNull(
                                ui.book.publishYear?.toString(),
                                ui.book.ratingLabel?.let { "★ $it" },
                                ui.book.providerDisplayName.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            if (chips.isNotBlank()) {
                                Text(chips, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                            }
                            if (matchedLibraryBook != null) {
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { onOpenInLibrary(matchedLibraryBook) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Symbols.Check, null, Modifier.size(13.dp), tint = Ink.Accent)
                                    Text(t("In library · Open", "En la biblioteca · Abrir"), color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                                    Icon(Symbols.Forward, null, Modifier.size(12.dp), tint = Ink.Accent)
                                }
                            }
                        }
                    }

                    if (!ui.book.description.isNullOrBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showSynopsis = !showSynopsis }
                                .padding(vertical = 4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(t("Synopsis", "Sinopsis"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                Icon(
                                    if (showSynopsis) Symbols.Up else Symbols.Down,
                                    null,
                                    Modifier.size(15.dp),
                                    tint = Ink.Muted,
                                )
                            }
                            if (showSynopsis) {
                                Spacer(Modifier.height(4.dp))
                                Text(ui.book.description.take(2_400), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                            }
                        }
                    }
                }
            }

            ui.recovery?.let { rec ->
                item(key = "recovery_banner") {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 2.dp).width(2.5.dp).height(44.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Error))
                        Spacer(Modifier.width(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val where = listOfNotNull(
                                rec.failedSource?.takeIf { it.isNotBlank() },
                                rec.failedIndexer?.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            Text(
                                if (where.isNotBlank()) t("Previous attempt failed on $where", "El intento anterior falló en $where")
                                else t("Previous download failed", "La descarga anterior falló"),
                                style = MaterialTheme.typography.labelMedium,
                                color = Ink.Error,
                            )
                            if (!rec.failedMessage.isNullOrBlank()) {
                                Text(rec.failedMessage, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                            }
                            Text(
                                t("Pick another provider below or switch to a different source.", "Elige otro proveedor abajo o cambia de fuente."),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                        }
                    }
                }
            }

            // Release Sources selector (Prowlarr, LibGen, Direct Download, Soulseek, IRC, etc.)
            item(key = "source_switcher") {
                Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        t("RELEASE SOURCES", "FUENTES DE VERSIONES"),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = Ink.Muted,
                    )
                    if (sources.isEmpty()) {
                        Text(
                            t("No ebook release sources are enabled in Shelfmark.", "No hay fuentes de libros electrónicos activadas en Shelfmark."),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Error,
                        )
                    } else {
                        DesktopUnderlineTabBar(
                            tabs = sources.map { DesktopUnderlineTab(it.name, it.displayName) },
                            selectedKey = ui.selectedSource.orEmpty(),
                            onSelect = onSelectSource,
                            tabSpacing = 16.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Consolidated borderless inline filter toolbar (Sort / Format / Provider) — zero stacked pill rows
            if (!ui.loading && ui.releases.isNotEmpty()) {
                item(key = "filters") {
                    var sortMenuOpen by remember { mutableStateOf(false) }
                    var formatMenuOpen by remember { mutableStateOf(false) }
                    var providerMenuOpen by remember { mutableStateOf(false) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DesktopInlineDropdownTrigger(
                            label = ui.releaseSort.localizedLabel(),
                            active = ui.releaseSort != DesktopShelfmarkReleaseSort.PDF_FIRST,
                            expanded = sortMenuOpen,
                            onExpand = { sortMenuOpen = true },
                            onDismiss = { sortMenuOpen = false },
                        ) {
                            DesktopShelfmarkReleaseSort.entries.forEach { sortOption ->
                                val active = ui.releaseSort == sortOption
                                DropdownMenuItem(
                                    text = { Text(sortOption.localizedLabel(), color = if (active) Ink.Accent else Ink.Text) },
                                    trailingIcon = if (active) { { Icon(Symbols.Check, null, Modifier.size(15.dp), tint = Ink.Accent) } } else null,
                                    onClick = { sortMenuOpen = false; onSelectSort(sortOption) },
                                )
                            }
                        }
                        if (formats.size > 1) {
                            val fmtLabel = if (ui.formatFilter == DesktopShelfmarkReleasesUi.ALL_FILTER) {
                                t("Format: All", "Formato: Todos")
                            } else ui.formatFilter
                            DesktopInlineDropdownTrigger(
                                label = fmtLabel,
                                active = ui.formatFilter != DesktopShelfmarkReleasesUi.ALL_FILTER,
                                expanded = formatMenuOpen,
                                onExpand = { formatMenuOpen = true },
                                onDismiss = { formatMenuOpen = false },
                            ) {
                                val allActive = ui.formatFilter == DesktopShelfmarkReleasesUi.ALL_FILTER
                                DropdownMenuItem(
                                    text = { Text(t("All (${ui.releases.size})", "Todos (${ui.releases.size})"), color = if (allActive) Ink.Accent else Ink.Text) },
                                    trailingIcon = if (allActive) { { Icon(Symbols.Check, null, Modifier.size(15.dp), tint = Ink.Accent) } } else null,
                                    onClick = { formatMenuOpen = false; onSelectFormat(DesktopShelfmarkReleasesUi.ALL_FILTER) },
                                )
                                formats.forEach { fmt ->
                                    val count = ui.releases.count { it.displayFormat.ifBlank { "OTHER" } == fmt }
                                    val active = ui.formatFilter == fmt
                                    DropdownMenuItem(
                                        text = { Text("$fmt ($count)", color = if (active) Ink.Accent else Ink.Text) },
                                        trailingIcon = if (active) { { Icon(Symbols.Check, null, Modifier.size(15.dp), tint = Ink.Accent) } } else null,
                                        onClick = { formatMenuOpen = false; onSelectFormat(fmt) },
                                    )
                                }
                            }
                        }
                        if (indexers.size > 1) {
                            val idxLabel = if (ui.indexerFilter == DesktopShelfmarkReleasesUi.ALL_FILTER) {
                                t("Provider: All", "Proveedor: Todos")
                            } else ui.indexerFilter
                            DesktopInlineDropdownTrigger(
                                label = idxLabel,
                                active = ui.indexerFilter != DesktopShelfmarkReleasesUi.ALL_FILTER,
                                expanded = providerMenuOpen,
                                onExpand = { providerMenuOpen = true },
                                onDismiss = { providerMenuOpen = false },
                            ) {
                                val allActive = ui.indexerFilter == DesktopShelfmarkReleasesUi.ALL_FILTER
                                DropdownMenuItem(
                                    text = { Text(t("All providers", "Todos los proveedores"), color = if (allActive) Ink.Accent else Ink.Text) },
                                    trailingIcon = if (allActive) { { Icon(Symbols.Check, null, Modifier.size(15.dp), tint = Ink.Accent) } } else null,
                                    onClick = { providerMenuOpen = false; onSelectIndexer(DesktopShelfmarkReleasesUi.ALL_FILTER) },
                                )
                                indexers.take(15).forEach { idx ->
                                    val active = ui.indexerFilter == idx
                                    DropdownMenuItem(
                                        text = { Text(idx, color = if (active) Ink.Accent else Ink.Text) },
                                        trailingIcon = if (active) { { Icon(Symbols.Check, null, Modifier.size(15.dp), tint = Ink.Accent) } } else null,
                                        onClick = { providerMenuOpen = false; onSelectIndexer(idx) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            when {
                ui.loading -> {
                    item(key = "releases_loading") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = Ink.Accent, strokeWidth = 2.2.dp)
                            Text(
                                if (activeSourceDisplay.isNotBlank()) t("Searching $activeSourceDisplay…", "Buscando en $activeSourceDisplay…")
                                else t("Searching releases…", "Buscando versiones…"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.Text,
                            )
                            Text(
                                t("Indexer and peer searches can take a few seconds.", "Las búsquedas en indexadores y pares pueden tardar unos segundos."),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                ui.error != null -> {
                    item(key = "releases_error") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                t("Couldn't load releases from $activeSourceDisplay", "No se pudieron cargar versiones de $activeSourceDisplay"),
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Error,
                            )
                            Text(ui.error, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                            OutlinedButton(onClick = onReload) {
                                Icon(Symbols.Refresh, null, Modifier.size(15.dp), tint = Ink.Accent)
                                Spacer(Modifier.width(6.dp))
                                Text(t("Retry", "Reintentar"), color = Ink.Text)
                            }
                        }
                    }
                }

                filtered.isEmpty() -> {
                    item(key = "releases_empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 30.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                if (ui.releases.isEmpty()) t("No releases on $activeSourceDisplay", "No hay versiones en $activeSourceDisplay")
                                else t("No releases match this filter", "Ninguna versión coincide con este filtro"),
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Text,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                when {
                                    ui.releases.isNotEmpty() -> t("Clear the active filters to see all releases.", "Quita los filtros activos para ver todas las versiones.")
                                    !ui.expandedSearch && sources.size > 1 -> t("Broaden the query or pick another source above.", "Amplía la búsqueda o elige otra fuente arriba.")
                                    !ui.expandedSearch -> t("Broaden the query to look for alternate editions.", "Amplía la búsqueda para encontrar ediciones alternativas.")
                                    sources.size > 1 -> t("Try selecting another source above.", "Prueba a seleccionar otra fuente arriba.")
                                    else -> t("No matching releases were returned.", "No se han encontrado versiones coincidentes.")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                textAlign = TextAlign.Center,
                            )
                            if (ui.releases.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        onSelectFormat(DesktopShelfmarkReleasesUi.ALL_FILTER)
                                        onSelectIndexer(DesktopShelfmarkReleasesUi.ALL_FILTER)
                                    },
                                ) {
                                    Text(t("Clear filters", "Quitar filtros"), color = Ink.Accent)
                                }
                            } else if (!ui.expandedSearch) {
                                OutlinedButton(onClick = onExpandSearch) {
                                    Icon(Symbols.Search, null, Modifier.size(15.dp), tint = Ink.Accent)
                                    Spacer(Modifier.width(6.dp))
                                    Text(t("Expand search", "Ampliar búsqueda"), color = Ink.Accent)
                                }
                            }
                        }
                    }
                }

                else -> {
                    item(key = "releases_top_divider") {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                    }
                    itemsIndexed(filtered, key = { _, rel -> "${rel.source}:${rel.sourceId}" }) { idx, release ->
                        val live = status.byId[release.sourceId]
                        val isQueueing = ui.queueingReleaseId == release.sourceId
                        DesktopShelfmarkReleaseRow(
                            release = release,
                            liveStatus = live,
                            queueing = isQueueing,
                            busyAny = ui.queueingReleaseId != null,
                            showDivider = idx < filtered.lastIndex,
                            onDownload = { onQueueRelease(release) },
                            onRetry = {
                                if (live != null && live.retryAvailable) onRetryDownload(live.id)
                                else onQueueRelease(release)
                            },
                        )
                    }
                    if (!ui.expandedSearch) {
                        item(key = "expand_footer") {
                            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                                TextButton(onClick = onExpandSearch) {
                                    Text(
                                        t("Not the right match? Expand search", "¿No es el resultado adecuado? Ampliar búsqueda"),
                                        color = Ink.Muted,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopShelfmarkReleaseRow(
    release: ShelfmarkRelease,
    liveStatus: ShelfmarkDownloadItem?,
    queueing: Boolean,
    busyAny: Boolean,
    showDivider: Boolean,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    val isFailed = liveStatus?.bucket == ShelfmarkQueueBucket.ERROR
    val isComplete = liveStatus?.bucket == ShelfmarkQueueBucket.COMPLETE
    val isActive = liveStatus?.bucket?.isActive == true
    val canTapRow = !busyAny && !queueing && !isActive && !isComplete
    val lang = LocalAppLanguage.current

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .let { mod ->
                    if (canTapRow) mod.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = if (isFailed) onRetry else onDownload) else mod
                }
                .padding(vertical = 10.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isFailed) {
                Box(Modifier.width(2.5.dp).height(40.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Error))
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (release.displayFormat.isNotBlank()) {
                        Text(
                            if (release.isPdf) t("PDF · Native", "PDF · Nativo") else release.displayFormat,
                            color = if (release.isPdf) Ink.Accent else Ink.Warm,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (!release.indexer.isNullOrBlank()) {
                        if (release.displayFormat.isNotBlank()) {
                            Text("·", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(
                            release.indexer,
                            color = Ink.Muted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (release.freeleech) {
                        Text("· FL", color = Ink.Accent.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
                    }
                }

                Text(
                    release.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                val statsParts = buildList {
                    release.size?.takeIf { it.isNotBlank() }?.let(::add)
                    if (release.seeders != null) {
                        add(tr("${release.seeders} seeders", "${release.seeders} semillas", lang))
                    } else if (!release.availability.isNullOrBlank()) {
                        add(release.availability)
                    } else if (release.hasFreeSlot == true) {
                        add(tr("Free slot", "Hueco libre", lang))
                    } else if (release.queueLength != null && release.queueLength > 0) {
                        add(tr("Queue ${release.queueLength}", "Cola ${release.queueLength}", lang))
                    }
                    release.fileCount?.takeIf { it > 1 }?.let { add(tr("$it files", "$it archivos", lang)) }
                    release.language?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                }
                if (statsParts.isNotEmpty()) {
                    Text(
                        statsParts.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isFailed) {
                    Text(
                        liveStatus?.statusMessage ?: t("Failed — try another provider or switch sources.", "Error: prueba con otro proveedor o cambia de fuente."),
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Error,
                    )
                } else if (isActive && !liveStatus?.statusMessage.isNullOrBlank()) {
                    Text(
                        liveStatus?.statusMessage.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Warm,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            when {
                queueing -> Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Accent, strokeWidth = 2.dp)
                }
                isActive -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 34.dp)) {
                    val p = liveStatus?.progress
                    if (p != null && p > 0f) {
                        CircularProgressIndicator(
                            progress = { p },
                            modifier = Modifier.size(18.dp),
                            color = Ink.Warm,
                            trackColor = Ink.Line,
                            strokeWidth = 1.8.dp,
                        )
                        Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    } else {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Warm, strokeWidth = 1.8.dp)
                    }
                }
                isComplete -> Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    Icon(Symbols.Check, t("Downloaded", "Descargado"), Modifier.size(18.dp), tint = Ink.Accent)
                }
                isFailed -> IconButton(onClick = onRetry, enabled = !busyAny, modifier = Modifier.size(34.dp)) {
                    Icon(Symbols.Refresh, t("Retry failed release", "Reintentar versión fallida"), Modifier.size(17.dp), tint = Ink.Error)
                }
                else -> IconButton(onClick = onDownload, enabled = !busyAny, modifier = Modifier.size(34.dp)) {
                    Icon(Symbols.Download, t("Download release", "Descargar versión"), Modifier.size(17.dp), tint = Ink.Accent)
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = Ink.Line.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun ShelfmarkActivityInspectorPanel(
    widthDp: Float,
    status: ShelfmarkStatusSnapshot,
    statusError: String?,
    libraryBooks: List<LibraryBook>,
    librarySyncing: Boolean,
    onRefreshStatus: () -> Unit,
    onClearFinished: () -> Unit,
    onTryAnother: (ShelfmarkDownloadItem) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onOpenInLibrary: (LibraryBook) -> Unit,
    onRefreshLibrary: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = Ink.Surface, modifier = Modifier.width(widthDp.dp).fillMaxHeight()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
        ) {
            item(key = "hdr") {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).height(32.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        t("Shelfmark activity", "Actividad de Shelfmark"),
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.Text,
                        modifier = Modifier.weight(1f),
                    )
                    if (status.items.any { it.bucket.isTerminal }) {
                        TextButton(onClick = onClearFinished, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text(t("Clear finished", "Borrar completadas"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                        }
                    }
                    IconButton(onClick = onRefreshStatus, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Refresh, t("Refresh status", "Actualizar estado"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (statusError != null) {
                item(key = "err") {
                    Text(statusError, style = MaterialTheme.typography.bodySmall, color = Ink.Error, modifier = Modifier.padding(bottom = 10.dp))
                }
            }

            if (status.isEmpty) {
                item(key = "empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(t("No active downloads", "Sin descargas activas"), style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                        Text(
                            t("Books you queue from Browse will appear here with live progress.", "Los libros que pongas en cola desde Explorar aparecerán aquí con su progreso en directo."),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                if (status.errors.isNotEmpty()) {
                    item(key = "sec_err") {
                        Text(
                            t("NEEDS ATTENTION · ${status.errors.size}", "REQUIERE ATENCIÓN · ${status.errors.size}"),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                            color = Ink.Error,
                            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(status.errors, key = { _, it -> "err_${it.id}" }) { idx, item ->
                        DesktopShelfmarkActivityRow(
                            item = item,
                            showDivider = idx < status.errors.lastIndex,
                            onTryAnother = { onTryAnother(item) },
                            onRetry = { onRetry(item.id) },
                            onCancel = { onCancel(item.id) },
                            onDismiss = { onDismiss(item.id) },
                        )
                    }
                }
                if (status.active.isNotEmpty()) {
                    item(key = "sec_act") {
                        Text(
                            t("IN PROGRESS · ${status.active.size}", "EN CURSO · ${status.active.size}"),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                            color = Ink.Warm,
                            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(status.active, key = { _, it -> "act_${it.id}" }) { idx, item ->
                        DesktopShelfmarkActivityRow(
                            item = item,
                            showDivider = idx < status.active.lastIndex,
                            onTryAnother = { onTryAnother(item) },
                            onRetry = { onRetry(item.id) },
                            onCancel = { onCancel(item.id) },
                            onDismiss = { onDismiss(item.id) },
                        )
                    }
                }
                if (status.completed.isNotEmpty()) {
                    item(key = "sec_cmp") {
                        Text(
                            t("COMPLETED · ${status.completed.size}", "COMPLETADAS · ${status.completed.size}"),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                            color = Ink.Accent,
                            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(status.completed, key = { _, it -> "cmp_${it.id}" }) { idx, item ->
                        val match = remember(libraryBooks, item.title, item.author) {
                            val authors = item.author.split(",", "&").map(String::trim).filter(String::isNotBlank)
                            findMatchingLibraryBook(item.title, authors, libraryBooks)
                        }
                        DesktopShelfmarkActivityRow(
                            item = item,
                            showDivider = idx < status.completed.lastIndex,
                            matchedLibraryBook = match,
                            librarySyncing = librarySyncing,
                            onOpenInLibrary = match?.let { b -> { onOpenInLibrary(b) } },
                            onRefreshLibrary = onRefreshLibrary,
                            onTryAnother = { onTryAnother(item) },
                            onRetry = { onRetry(item.id) },
                            onCancel = { onCancel(item.id) },
                            onDismiss = { onDismiss(item.id) },
                        )
                    }
                }
                if (status.cancelled.isNotEmpty()) {
                    item(key = "sec_cnc") {
                        Text(
                            t("CANCELLED · ${status.cancelled.size}", "CANCELADAS · ${status.cancelled.size}"),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                            color = Ink.Muted,
                            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(status.cancelled, key = { _, it -> "cnc_${it.id}" }) { idx, item ->
                        DesktopShelfmarkActivityRow(
                            item = item,
                            showDivider = idx < status.cancelled.lastIndex,
                            onTryAnother = { onTryAnother(item) },
                            onRetry = { onRetry(item.id) },
                            onCancel = { onCancel(item.id) },
                            onDismiss = { onDismiss(item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopShelfmarkActivityRow(
    item: ShelfmarkDownloadItem,
    showDivider: Boolean,
    matchedLibraryBook: LibraryBook? = null,
    librarySyncing: Boolean = false,
    onOpenInLibrary: (() -> Unit)? = null,
    onRefreshLibrary: () -> Unit = {},
    onTryAnother: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isError = item.bucket == ShelfmarkQueueBucket.ERROR
    val isActive = item.bucket.isActive
    val isComplete = item.bucket == ShelfmarkQueueBucket.COMPLETE

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(item.title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val meta = listOfNotNull(
            item.author.takeIf { it.isNotBlank() },
            item.sourceLabel.takeIf { it.isNotBlank() },
            item.format?.uppercase(),
            item.size,
        ).joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(meta, style = MaterialTheme.typography.labelSmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (isActive) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.statusMessage?.takeIf { it.isNotBlank() } ?: item.bucket.localizedLabel(),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Warm,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.progress?.let { p ->
                    Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                }
            }
            val prog = item.progress
            if (prog != null && prog > 0f) {
                LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Ink.Warm, trackColor = Ink.Line)
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = Ink.Warm, trackColor = Ink.Line)
            }
        }
        if (isError) {
            Text(item.statusMessage ?: t("Download failed.", "Error de descarga."), style = MaterialTheme.typography.labelSmall, color = Ink.Error)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                isError -> {
                    TextButton(onClick = onTryAnother, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Try another release", "Probar otra versión"), style = MaterialTheme.typography.labelSmall, color = Ink.Error)
                    }
                    if (item.retryAvailable) {
                        TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(t("Retry", "Reintentar"), style = MaterialTheme.typography.labelSmall, color = Ink.Text)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    }
                }
                isActive -> {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Cancel", "Cancelar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    }
                }
                isComplete -> {
                    if (onOpenInLibrary != null) {
                        TextButton(onClick = onOpenInLibrary, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(t("Open in Library", "Abrir en Biblioteca"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                        }
                    } else {
                        TextButton(onClick = onRefreshLibrary, enabled = !librarySyncing, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(if (librarySyncing) t("Syncing…", "Sincronizando…") else t("Sync library", "Sincronizar biblioteca"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    }
                }
                else -> {
                    TextButton(onClick = onTryAnother, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Try another release", "Probar otra versión"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    }
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = Ink.Line.copy(alpha = 0.4f))
        }
    }
}

@Composable
internal fun InspectorActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Ink.Background)
            .border(1.dp, Ink.Line.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

internal class DesktopArtwork(
    val cache: DesktopCovers,
    val calibre: Connection?,
    val suwayomi: SuwayomiClient?,
    val shelfmark: ShelfmarkClient?,
    val localMode: Boolean = false,
)

internal val LocalArtwork = staticCompositionLocalOf<DesktopArtwork?> { null }

@Composable
internal fun DesktopCoverArtwork(book: BookEntity, modifier: Modifier) {
    CoverImage(
        title = book.title,
        author = book.author.ifBlank { book.publisher },
        seedKey = book.id,
        revision = Triple(book.coverUrl, book.revision, book.coverPath),
        modifier = modifier,
        peek = { cache.peekBook(book) },
        load = { cache.book(book, calibre) },
    )
}

@Composable
internal fun DesktopCoverArtwork(series: MangaSeriesEntity, modifier: Modifier) {
    CoverImage(
        title = series.title,
        author = series.author,
        seedKey = series.id,
        revision = series.thumbnailUrl to series.coverPath,
        modifier = modifier,
        peek = { cache.peekManga(series) },
        load = { cache.manga(series, suwayomi) },
    )
}

@Composable
internal fun DesktopCoverArtwork(series: RemoteMangaSeries, modifier: Modifier) {
    val url = series.thumbnailUrl ?: "/api/v1/manga/${series.remoteId}/thumbnail"
    CoverImage(
        title = series.title,
        author = series.author,
        seedKey = series.remoteId.toString(),
        revision = url to series.sourceId,
        modifier = modifier,
        peek = {
            if (localMode || (suwayomi == null && url.startsWith("http", ignoreCase = true))) {
                cache.peekLocalBrowse(url, series.sourceId)
            } else {
                suwayomi?.let { cache.peekBrowse(url, it) }
            }
        },
        load = {
            if (localMode || (suwayomi == null && url.startsWith("http", ignoreCase = true))) {
                cache.localBrowse(url, series.sourceId)
            } else {
                suwayomi?.let { cache.browse(url, it) }
            }
        },
    )
}

@Composable
internal fun DesktopRemoteIcon(
    url: String?,
    fallback: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier.size(26.dp),
) {
    val artwork = LocalArtwork.current
    var loaded by remember(artwork, url) {
        mutableStateOf(
            if (url.isNullOrBlank() || artwork == null) null
            else if (artwork.localMode || (artwork.suwayomi == null && url.startsWith("http", ignoreCase = true))) {
                artwork.cache.peekLocalBrowse(url, null)
            } else {
                artwork.suwayomi?.let { artwork.cache.peekBrowse(url, it) }
            },
        )
    }
    LaunchedEffect(artwork, url) {
        if (url.isNullOrBlank() || artwork == null) {
            loaded = null
            return@LaunchedEffect
        }
        val hit = if (artwork.localMode || (artwork.suwayomi == null && url.startsWith("http", ignoreCase = true))) {
            artwork.cache.peekLocalBrowse(url, null) ?: artwork.cache.localBrowse(url, null)
        } else {
            artwork.suwayomi?.let { artwork.cache.peekBrowse(url, it) ?: artwork.cache.browse(url, it) }
        }
        loaded = hit
    }
    Box(
        modifier = modifier.clip(RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = loaded
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
            )
        } else {
            Icon(fallback, null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DesktopCoverArtwork(book: ShelfmarkBook, modifier: Modifier) {
    CoverImage(
        title = book.title,
        author = book.authorText,
        seedKey = book.stableKey,
        revision = book.coverUrl,
        modifier = modifier,
        peek = { shelfmark?.let { client -> book.coverUrl?.let { cache.peekShelfmark(it, client) } } },
        load = { shelfmark?.let { client -> book.coverUrl?.let { cache.shelfmark(it, client) } } },
    )
}

@Composable
private fun CoverImage(
    title: String,
    author: String,
    seedKey: String,
    revision: Any?,
    modifier: Modifier,
    peek: DesktopArtwork.() -> ImageBitmap? = { null },
    load: suspend DesktopArtwork.() -> ImageBitmap?,
) {
    val artwork = LocalArtwork.current
    var loaded by remember(artwork, seedKey) { mutableStateOf(artwork?.peek()) }
    LaunchedEffect(artwork, seedKey, revision) {
        val hit = artwork?.peek()
        if (hit != null) {
            loaded = hit
        } else {
            loaded = artwork?.load()
        }
    }
    val bmp = loaded
    if (bmp != null) {
        Image(bmp, contentDescription = title, contentScale = ContentScale.Crop, modifier = modifier, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
    } else {
        // Refined editorial cover card matching Dandelion Editions aesthetic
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
                .padding(if (true) 6.dp else 8.dp),
        ) {
            val isSmall = maxWidth < 105.dp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, inkCol.copy(alpha = 0.25f), RoundedCornerShape(2.dp))
                    .padding(if (isSmall) 6.dp else 10.dp),
            ) {
                Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        if (!isSmall) {
                            Text(
                                text = "DANDELION EDITIONS",
                                fontSize = 7.5.sp,
                                letterSpacing = 0.8.sp,
                                color = inkCol.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(
                            text = title.uppercase(),
                            fontFamily = FontFamily.Serif,
                            fontSize = if (isSmall) 10.5.sp else 14.sp,
                            lineHeight = if (isSmall) 13.sp else 17.sp,
                            color = inkCol,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (author.isNotBlank()) {
                        Text(
                            text = author.uppercase(),
                            fontSize = if (isSmall) 6.5.sp else 8.sp,
                            letterSpacing = 0.5.sp,
                            color = inkCol.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
