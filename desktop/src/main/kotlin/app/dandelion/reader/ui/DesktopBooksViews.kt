package app.dandelion.reader.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import java.io.File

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
): List<LibraryBook> {
    val search = SearchQuery(filter.query)
    val base = all.filter { item ->
        val b = item.book
        val matchesDest = when (destination) {
            DesktopDestination.BOOKS_READING -> item.progress != null && item.progress.started && !item.progress.finished
            DesktopDestination.BOOKS_DOWNLOADED -> item.download?.state == DownloadEntity.READY
            else -> true
        }
        val matchesHideNonPdf = !prefs.bookHideNonPdf || b.hasPdf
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
        matchesDest && matchesHideNonPdf && matchesDownloaded && matchesStatus &&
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
    filter: DesktopBookFilter,
    preferences: DesktopAppPreferences,
    syncing: Boolean,
    syncError: String?,
    downloadsDirLabel: String,
    showFilterInspector: Boolean,
    selectedBookId: String?,
    onFilterChange: (DesktopBookFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onSelectBook: (String?) -> Unit,
    onCloseFilterInspector: () -> Unit,
    onOpenBook: (LibraryBook) -> Unit,
    onDownloadBook: (BookEntity) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRemoveDownload: (BookEntity) -> Unit,
    onMarkUnread: (String) -> Unit,
    onUpdateLocalMetadata: (String, String, List<String>, String, List<String>, String) -> Unit,
    onImportPdf: () -> Unit,
) {
    val visibleBooks = remember(allBooks, destination, filter, preferences.bookSort, preferences.bookSortAscending, preferences.bookHideNonPdf) {
        filterAndSortBooks(allBooks, destination, filter, preferences)
    }
    val selectedBook = remember(allBooks, selectedBookId) { allBooks.firstOrNull { it.book.id == selectedBookId } }

    val heading = when (destination) {
        DesktopDestination.BOOKS_READING -> t("Reading", "Leyendo")
        DesktopDestination.BOOKS_DOWNLOADED -> t("Downloaded", "Descargados")
        else -> t("Library", "Biblioteca")
    }

    Row(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        // Primary Books Canvas
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = 28.dp, vertical = 22.dp),
        ) {
            // Clean Dandelion header matching Android — title + sleek rounded desktop search bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = heading,
                    style = MaterialTheme.typography.displaySmall,
                    color = Ink.Text,
                )

                DesktopSearchBar(
                    value = filter.query,
                    onValueChange = { onFilterChange(filter.copy(query = it)) },
                    placeholder = t("Search your library", "Busca en tu biblioteca"),
                    modifier = Modifier.width(340.dp),
                )
            }

            if (syncing || filter.hasActive || destination == DesktopDestination.BOOKS_DOWNLOADED) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = Ink.Surface,
                    border = BorderStroke(1.dp, Ink.Error.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = syncError,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Error,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            if (visibleBooks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Symbols.Library, null, tint = Ink.Muted.copy(alpha = 0.5f), modifier = Modifier.size(40.dp))
                        Text(
                            text = if (allBooks.isEmpty()) t("Your bookshelf is quiet", "Tu estantería está tranquila") else t("No matching books", "Ningún libro coincide"),
                            style = MaterialTheme.typography.headlineMedium,
                            color = Ink.Text,
                        )
                        Text(
                            text = if (allBooks.isEmpty()) {
                                t(
                                    "Connect a Calibre-Web server or import local PDFs from the left column.",
                                    "Conecta un servidor Calibre-Web o importa archivos PDF locales desde la columna izquierda.",
                                )
                            } else {
                                t(
                                    "Try clearing your search or adjusting filters.",
                                    "Prueba a borrar la búsqueda o ajustar los filtros.",
                                )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                        )
                        if (allBooks.isEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = onImportPdf,
                                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                            ) {
                                Icon(Symbols.File, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(t("Import Local PDF", "Importar PDF local"))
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
                    GridCells.Adaptive(minSize = 158.dp)
                }
                LazyVerticalGrid(
                    columns = columns,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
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

        // Right-hand Inspector: Filter & View Panel OR Book Detail Panel
        if (showFilterInspector) {
            VerticalDivider(color = Ink.Line)
            BooksFilterInspectorPanel(
                allBooks = allBooks,
                filter = filter,
                preferences = preferences,
                onFilterChange = onFilterChange,
                onUpdatePreferences = onUpdatePreferences,
                onClose = onCloseFilterInspector,
            )
        } else if (selectedBook != null) {
            VerticalDivider(color = Ink.Line)
            BookDetailInspectorPanel(
                item = selectedBook,
                onOpen = { onOpenBook(selectedBook) },
                onDownload = { onDownloadBook(selectedBook.book) },
                onCancelDownload = { onCancelDownload(selectedBook.book.id) },
                onRemoveDownload = { onRemoveDownload(selectedBook.book) },
                onMarkUnread = { onMarkUnread(selectedBook.book.id) },
                onUpdateLocalMetadata = onUpdateLocalMetadata,
                onClose = { onSelectBook(null) },
            )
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
            .padding(if (selected) 8.dp else 4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
        ) {
            DesktopCoverArtwork(book, Modifier.fillMaxSize())
            // Downloaded / Progress pill in top-right
            if (downloaded || downloading) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xCC0D1011),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) {
                    if (downloading) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Ink.Accent,
                            modifier = Modifier.padding(5.dp).size(12.dp),
                        )
                    } else {
                        Icon(
                            Symbols.Downloaded,
                            contentDescription = t("Downloaded", "Descargado"),
                            tint = Ink.Accent,
                            modifier = Modifier.padding(5.dp).size(12.dp),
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
        if (book.author.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = book.author,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!book.hasPdf) {
            Spacer(Modifier.height(2.dp))
            Text(t("PDF unavailable", "PDF no disponible"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted.copy(alpha = 0.7f))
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
            if (book.author.isNotBlank()) {
                Text(book.author, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1)
            }
            if (book.series.isNotBlank()) {
                Text(book.series, style = MaterialTheme.typography.labelSmall, color = Ink.Warm, maxLines = 1)
            }
        }
        if (item.download?.state == DownloadEntity.READY) {
            Icon(Symbols.Downloaded, t("Downloaded", "Descargado"), tint = Ink.Accent, modifier = Modifier.size(16.dp))
        }
        OutlinedButton(onClick = onOpen, enabled = book.hasPdf) {
            Text(if (item.progress?.started == true) t("Continue", "Continuar") else t("Read", "Leer"))
        }
    }
}

@Composable
private fun BookDetailInspectorPanel(
    item: LibraryBook,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onMarkUnread: () -> Unit,
    onUpdateLocalMetadata: (String, String, List<String>, String, List<String>, String) -> Unit,
    onClose: () -> Unit,
) {
    val book = item.book
    val dl = item.download
    val downloaded = dl?.state == DownloadEntity.READY
    val downloading = dl?.active == true
    var editingMeta by remember(book.id) { mutableStateOf(false) }

    Surface(color = Ink.Surface, modifier = Modifier.width(336.dp).fillMaxHeight()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Book details", "Detalles del libro"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DesktopCoverArtwork(book, Modifier.size(92.dp, 134.dp).clip(RoundedCornerShape(6.dp)))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(book.title, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                    if (book.author.isNotBlank()) {
                        Text(book.author, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                    }
                    if (book.series.isNotBlank()) {
                        Text(book.series, style = MaterialTheme.typography.labelMedium, color = Ink.Warm)
                    }
                    if (book.pdfBytes > 0L) {
                        Text("PDF · ${formatBytes(book.pdfBytes)}", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                    }
                    if (book.isLocal) {
                        Text(t("Local PDF", "PDF local"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                    }
                }
            }

            // Primary action button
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
                            t("Continue reading (p. ${item.progress.page + 1})", "Seguir leyendo (pág. ${item.progress.page + 1})")
                        } else {
                            t("Read now", "Leer ahora")
                        },
                    )
                }
            } else if (downloading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val pct = if (dl.total > 0L) (dl.bytes.toFloat() / dl.total).coerceIn(0f, 1f) else null
                    if (pct != null) LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth(), color = Ink.Accent)
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Ink.Accent)
                    OutlinedButton(onClick = onCancelDownload, modifier = Modifier.fillMaxWidth()) {
                        Text(t("Cancel download", "Cancelar descarga"))
                    }
                }
            } else if (book.hasPdf) {
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Symbols.Download, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t("Download to Documents\\DandelionReader", "Descargar en Documents\\DandelionReader"))
                }
            }

            if (dl?.error != null) {
                Text(dl.error, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
            }

            // Clean flat secondary actions (matching Android ActionRow — no boxed pill per button)
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            Column {
                if (downloaded && dl?.path != null) {
                    DesktopActionRow(t("Show in folder", "Mostrar en carpeta"), Symbols.Export, subtitle = File(dl.path).name) {
                        WindowsPlatform.openInFileManager(File(dl.path))
                    }
                }
                if (item.progress != null) {
                    DesktopActionRow(t("Mark unread", "Marcar como no leído"), Symbols.Restart) { onMarkUnread() }
                }
                if (book.isLocal) {
                    DesktopActionRow(t("Edit details", "Editar detalles"), Symbols.Edit) { editingMeta = true }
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

            if (book.tags.isNotEmpty()) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                Text(t("Tags", "Etiquetas"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                Text(book.tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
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
                    OutlinedTextField(series, { series = it }, label = { Text(t("Series", "Serie")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(tags, { tags = it }, label = { Text(t("Tags (comma-separated)", "Etiquetas (separadas por comas)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(desc, { desc = it }, label = { Text(t("Description", "Descripción")) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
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
    allBooks: List<LibraryBook>,
    filter: DesktopBookFilter,
    preferences: DesktopAppPreferences,
    onFilterChange: (DesktopBookFilter) -> Unit,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onClose: () -> Unit,
) {
    val authors = remember(allBooks) { allBooks.flatMap { it.book.authors }.distinct().sorted().take(12) }
    val series = remember(allBooks) { allBooks.map { it.book.series }.filter(String::isNotBlank).distinct().sorted().take(12) }
    val tags = remember(allBooks) { allBooks.flatMap { it.book.tags }.distinct().sorted().take(16) }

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
                Text(t("Hide non-PDF books", "Ocultar libros sin PDF"), style = MaterialTheme.typography.bodyMedium)
                Switch(preferences.bookHideNonPdf, { v -> onUpdatePreferences { it.copy(bookHideNonPdf = v) } })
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
        }
    }
}

@Composable
fun DesktopShelfmarkWorkspace(
    connected: Boolean,
    libraryBooks: List<LibraryBook>,
    status: ShelfmarkStatusSnapshot,
    sources: List<ShelfmarkReleaseSource>,
    searchResults: List<ShelfmarkBook>,
    selectedBook: ShelfmarkBook?,
    releases: List<ShelfmarkRelease>,
    searching: Boolean,
    loadingReleases: Boolean,
    query: String,
    formatFilter: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onSelectBook: (ShelfmarkBook) -> Unit,
    onFormatFilterChange: (String) -> Unit,
    onQueueRelease: (ShelfmarkBook, ShelfmarkRelease) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onOpenInLibrary: (LibraryBook) -> Unit,
    onOpenServers: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 22.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(t("Browse", "Explorar"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DesktopSearchBar(
                        value = query,
                        onValueChange = onQueryChange,
                        placeholder = t("Search books to download…", "Buscar libros para descargar…"),
                        modifier = Modifier.width(300.dp),
                    )
                    Button(
                        onClick = { onSearch(query) },
                        enabled = connected && query.isNotBlank() && !searching,
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    ) {
                        Text(if (searching) t("Searching…", "Buscando…") else t("Search", "Buscar"))
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (!connected) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Symbols.Browse, null, tint = Ink.Muted.copy(alpha = 0.5f), modifier = Modifier.size(38.dp))
                        Text(t("Connect Shelfmark", "Conectar Shelfmark"), style = MaterialTheme.typography.headlineMedium)
                        Text(
                            t(
                                "Search metadata providers, pick PDF/EPUB releases, and track ingest into Calibre-Web.",
                                "Busca en proveedores de metadatos, elige versiones en PDF o EPUB y sigue su importación en Calibre-Web.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                        )
                        Button(onClick = onOpenServers) { Text(t("Configure Shelfmark Server", "Configurar servidor Shelfmark")) }
                    }
                }
            } else {
                // Active downloads banner
                val activeDownloads = status.active
                if (activeDownloads.isNotEmpty()) {
                    Surface(
                        color = Ink.Surface,
                        border = BorderStroke(1.dp, Ink.Accent.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t("ACTIVE DOWNLOADS (${activeDownloads.size})", "DESCARGAS ACTIVAS (${activeDownloads.size})"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                            activeDownloads.forEach { item ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(item.statusMessage?.takeIf { it.isNotBlank() } ?: item.bucket.localizedLabel(), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    TextButton(onClick = { onCancelDownload(item.id) }) { Text(t("Cancel", "Cancelar")) }
                                }
                            }
                        }
                    }
                }

                if (searchResults.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (searching) {
                                t("Searching metadata providers…", "Buscando en proveedores de metadatos…")
                            } else {
                                t("Search for a title or author above to browse releases.", "Busca un título o autor arriba para explorar las versiones disponibles.")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(searchResults, key = { it.stableKey }) { book ->
                            val match = remember(book, libraryBooks) { findMatchingLibraryBook(book.title, book.authors, libraryBooks) }
                            val isSel = selectedBook?.stableKey == book.stableKey
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSel) Ink.Raised else Ink.Surface)
                                    .border(1.dp, if (isSel) Ink.Accent else Ink.Line, RoundedCornerShape(10.dp))
                                    .clickable { onSelectBook(book) }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                DesktopCoverArtwork(book, Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(4.dp)))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(book.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                                        if (match != null) {
                                            Surface(color = Ink.Accent.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                                                Text(t("In library", "En la biblioteca"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                            }
                                        }
                                    }
                                    Text(book.authors.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                    val pubYear = book.publishYear
                                    if (pubYear != null) {
                                        Text(pubYear.toString(), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                }
                                if (match != null) {
                                    OutlinedButton(onClick = { onOpenInLibrary(match) }) { Text(t("Open in Library", "Abrir en la biblioteca")) }
                                } else {
                                    Text(t("Inspect releases →", "Ver versiones →"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Right-hand Releases Inspector
        if (selectedBook != null) {
            val lang = LocalAppLanguage.current
            VerticalDivider(color = Ink.Line)
            Surface(color = Ink.Surface, modifier = Modifier.width(360.dp).fillMaxHeight()) {
                Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(t("RELEASES", "VERSIONES"), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp), color = Ink.Muted)
                    Text(selectedBook.title, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                    CleanSegmentedTray(
                        options = listOf("ALL", "PDF", "EPUB"),
                        selected = formatFilter,
                        labelOf = { if (it == "ALL") tr("All", "Todos", lang) else it },
                        onSelect = onFormatFilterChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HorizontalDivider(color = Ink.Line)
                    val filtered = remember(releases, formatFilter) {
                        if (formatFilter == "ALL") releases
                        else releases.filter { it.format.equals(formatFilter, ignoreCase = true) }
                    }
                    if (loadingReleases) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Ink.Accent)
                        }
                    } else if (filtered.isEmpty()) {
                        Text(t("No matching releases found.", "No se han encontrado versiones coincidentes."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(filtered) { rel ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(Ink.Background)
                                        .border(1.dp, Ink.Line, RoundedCornerShape(9.dp))
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(rel.title, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            rel.format?.uppercase(),
                                            rel.size,
                                            rel.source,
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Ink.Muted,
                                    )
                                    Button(
                                        onClick = { onQueueRelease(selectedBook, rel) },
                                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(t("Send to Shelfmark", "Enviar a Shelfmark"))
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
)

internal val LocalArtwork = staticCompositionLocalOf<DesktopArtwork?> { null }

@Composable
internal fun DesktopCoverArtwork(book: BookEntity, modifier: Modifier) {
    CoverImage(
        title = book.title,
        author = book.author,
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
        revision = url,
        modifier = modifier,
        peek = { suwayomi?.let { cache.peekBrowse(url, it) } },
        load = { suwayomi?.let { cache.browse(url, it) } },
    )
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
        Image(bmp, contentDescription = title, contentScale = ContentScale.Crop, modifier = modifier, filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium)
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
