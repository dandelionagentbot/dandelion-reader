package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.R
import app.dandelion.reader.data.AppMode
import app.dandelion.reader.data.LibraryBook
import app.dandelion.reader.data.findMatchingLibraryBook
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.localizedLabel
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.*
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShelfmarkBrowseTab(
    vm: ShelfmarkViewModel,
    isActivePage: Boolean,
    insets: PaddingValues,
    libraryBooks: List<LibraryBook> = emptyList(),
    onOpenLibraryBook: (LibraryBook) -> Unit = {},
    onSettings: () -> Unit,
    onConnectShelfmark: () -> Unit,
    onSwitchMode: ((AppMode) -> Unit)? = null,
) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val statusError by vm.statusError.collectAsStateWithLifecycle()
    val browseRefreshing by vm.browseRefreshing.collectAsStateWithLifecycle()
    val searchUi by vm.searchUi.collectAsStateWithLifecycle()
    val recentQueries by vm.recentQueries.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = browseRefreshing,
        isRefreshingNow = { vm.browseRefreshing.value },
    )

    DisposableEffect(isActivePage, vm) {
        vm.setBrowseVisible(isActivePage)
        onDispose { if (isActivePage) vm.setBrowseVisible(false) }
    }

    if (connection == null) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = insets.calculateTopPadding() + 14.dp,
                    bottom = insets.calculateBottomPadding() + 24.dp,
                ),
        ) {
            AppScreenHeader(
                title = t("Browse", "Explorar"),
                activeMode = AppMode.BOOKS,
                onSwitchMode = onSwitchMode,
                trailingActions = {
                    IconButton(onSettings) {
                        Icon(Symbols.Settings, t("Settings", "Ajustes"), tint = Ink.Text, modifier = Modifier.size(22.dp))
                    }
                },
            )
            Spacer(Modifier.height(28.dp))
            ShelfmarkOnboardingCard(onConnect = onConnectShelfmark)
        }
        return
    }

    val sortOptions = config?.sortOptions ?: ShelfmarkConfig.defaultSortOptions
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
    val isSearchingOrShowingResults = searchUi.hasSearched || vm.searchState.text.isNotBlank()

    // Auto-paginate when scrolling near the end of Shelfmark results.
    LaunchedEffect(gridState, searchUi.hasMore, searchUi.loadingMore, searchUi.books.size) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= (info.totalItemsCount - 6).coerceAtLeast(0)
        }.collect { nearEnd ->
            if (nearEnd && searchUi.hasMore && !searchUi.loadingMore && !searchUi.loading && searchUi.books.isNotEmpty()) {
                vm.loadMoreResults()
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = browseRefreshing,
        onRefresh = vm::refreshBrowse,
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
        LazyVerticalGrid(
            columns = GridCells.Adaptive((108 * density.fontScale.coerceIn(1f, 1.65f)).dp),
            state = gridState,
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
            item(key = "heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                Column(Modifier.fillMaxWidth()) {
                    AppScreenHeader(
                        title = t("Browse", "Explorar"),
                        activeMode = AppMode.BOOKS,
                        onSwitchMode = onSwitchMode,
                        leadingActions = {
                            IconButton(onClick = vm::openActivitySheet) {
                                Box {
                                    Icon(
                                        Symbols.Download,
                                        t("Shelfmark activity", "Actividad de Shelfmark"),
                                        tint = when {
                                            status.errorCount > 0 -> Ink.Error
                                            status.activeCount > 0 -> Ink.Warm
                                            else -> Ink.Text
                                        },
                                        modifier = Modifier.size(22.dp),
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
                        },
                        trailingActions = {
                            IconButton(onSettings) {
                                Icon(Symbols.Settings, t("Settings", "Ajustes"), tint = Ink.Text, modifier = Modifier.size(22.dp))
                            }
                        },
                    )
                    Spacer(Modifier.height(16.dp))
                    SearchField(
                        state = vm.searchState,
                        placeholder = t("Search books via Shelfmark", "Buscar libros en Shelfmark"),
                        onSearch = {
                            focusManager.clearFocus()
                            vm.submitSearch()
                        },
                        onClear = vm::clearSearch,
                        trailing = {
                            IconButton(
                                onClick = {
                                    focusManager.clearFocus()
                                    vm.submitSearch()
                                },
                                enabled = vm.searchState.text.isNotBlank() && !searchUi.loading,
                            ) {
                                Icon(
                                    Symbols.Forward,
                                    t("Search Shelfmark", "Buscar en Shelfmark"),
                                    Modifier.size(20.dp),
                                    tint = if (vm.searchState.text.isNotBlank()) Ink.Accent else Ink.Muted.copy(alpha = .5f),
                                )
                            }
                        },
                    )
                }
            }

            val showCompletedSummary = !isSearchingOrShowingResults && status.errorCount == 0 && status.activeCount == 0 && status.completed.isNotEmpty()
            if (status.errorCount > 0 || status.activeCount > 0 || showCompletedSummary || statusError != null) {
                item(key = "activity_banner", span = { GridItemSpan(maxLineSpan) }, contentType = "activity_banner") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (status.errorCount > 0) {
                            ShelfmarkErrorSummaryStrip(
                                errors = status.errors,
                                onTryAnother = { item -> vm.tryAnotherRelease(item) },
                                onOpenActivity = vm::openActivitySheet,
                            )
                        }
                        if (status.activeCount > 0) {
                            ShelfmarkActiveSummaryStrip(
                                active = status.active,
                                onOpenActivity = vm::openActivitySheet,
                            )
                        } else if (showCompletedSummary) {
                            ShelfmarkCompletedSummaryLine(
                                completedCount = status.completed.size,
                                onOpenActivity = vm::openActivitySheet,
                            )
                        }
                        if (statusError != null) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Symbols.CloudOff, null, Modifier.size(15.dp), tint = Ink.Muted)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    statusError.orEmpty(),
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Muted,
                                )
                                TextButton(onClick = { vm.refreshStatus(manual = true) }) { Text(t("Retry", "Reintentar")) }
                            }
                        }
                    }
                }
            }

            if (searchUi.hasSearched) {
                item(key = "sort_row", span = { GridItemSpan(maxLineSpan) }, contentType = "sort_row") {
                    val lang = LocalAppLanguage.current
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(sortOptions, key = { it.value }) { option ->
                                val selected = searchUi.sort == option.value
                                ShelfmarkPillChip(
                                    label = SharedLabels.shelfmarkSortOption(option.value, option.label, lang),
                                    selected = selected,
                                    onSheet = false,
                                    onClick = { vm.setSort(option.value) },
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (searchUi.loading && searchUi.books.isEmpty()) t("Searching…", "Buscando…") else t("Search results", "Resultados de búsqueda"),
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Text,
                            )
                            Spacer(Modifier.weight(1f))
                            if (!searchUi.loading && searchUi.totalFound > 0) {
                                Text(
                                    t("${searchUi.totalFound} found", "${searchUi.totalFound} encontrados"),
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }

            when {
                !searchUi.hasSearched -> {
                    if (recentQueries.isNotEmpty()) {
                        item(key = "recent_queries", span = { GridItemSpan(maxLineSpan) }, contentType = "recent_queries") {
                            ShelfmarkRecentSearches(
                                recentQueries = recentQueries,
                                onSelectQuery = { q -> vm.submitSearch(q) },
                                onRemoveQuery = vm::removeRecentQuery,
                                onClearAll = vm::clearRecentQueries,
                            )
                        }
                    } else {
                        item(key = "browse_hint", span = { GridItemSpan(maxLineSpan) }, contentType = "browse_hint") {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(t("Search for a book", "Busca un libro"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                Text(
                                    t(
                                        "Find titles by name, author, or ISBN and queue native PDF or EPUB releases directly into your library.",
                                        "Encuentra títulos por nombre, autor o ISBN y envía versiones en PDF o EPUB directamente a tu biblioteca.",
                                    ),
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                searchUi.loading && searchUi.books.isEmpty() -> {
                    item(key = "loading", span = { GridItemSpan(maxLineSpan) }, contentType = "loading") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 56.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = Ink.Accent, strokeWidth = 2.2.dp)
                            Text(t("Searching Shelfmark…", "Buscando en Shelfmark…"), style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                        }
                    }
                }

                searchUi.error != null && searchUi.books.isEmpty() -> {
                    item(key = "search_error", span = { GridItemSpan(maxLineSpan) }, contentType = "search_error") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 44.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(t("Search failed", "Error en la búsqueda"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Text(searchUi.error.orEmpty(), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = { vm.submitSearch() },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(.5.dp, Ink.Line),
                            ) {
                                Text(t("Try again", "Reintentar"), color = Ink.Accent)
                            }
                        }
                    }
                }

                searchUi.books.isEmpty() -> {
                    item(key = "empty_results", span = { GridItemSpan(maxLineSpan) }, contentType = "empty_results") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(t("No books found", "No se han encontrado libros"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                t("Try a different title, author, or ISBN.", "Prueba con otro título, autor o ISBN."),
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                else -> {
                    items(searchUi.books, key = { it.stableKey }, contentType = { "shelfmark_book" }) { book ->
                        val bookDownloadStatus = remember(status.items, book.title, book.provider, book.providerId) {
                            status.items.firstOrNull { item ->
                                (!item.providerId.isNullOrBlank() && item.providerId == book.providerId &&
                                    (item.provider.isNullOrBlank() || item.provider.equals(book.provider, ignoreCase = true))) ||
                                    item.title.equals(book.title, ignoreCase = true)
                            }
                        }
                        val inLibrary = remember(libraryBooks, book.title, book.authors) {
                            findMatchingLibraryBook(book.title, book.authors, libraryBooks) != null
                        }
                        ShelfmarkBookTile(
                            book = book,
                            vm = vm,
                            downloadItem = bookDownloadStatus,
                            inLibrary = inLibrary,
                            onClick = { vm.openBook(book) },
                        )
                    }
                    if (searchUi.hasMore) {
                        item(key = "load_more", span = { GridItemSpan(maxLineSpan) }, contentType = "load_more") {
                            Box(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                                if (searchUi.loadingMore) {
                                    CircularProgressIndicator(Modifier.size(22.dp), color = Ink.Accent, strokeWidth = 2.dp)
                                } else {
                                    OutlinedButton(
                                        onClick = vm::loadMoreResults,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(.5.dp, Ink.Line),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Accent),
                                    ) {
                                        Text(t("Load more results", "Cargar más resultados"))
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
private fun ShelfmarkOnboardingCard(onConnect: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.Surface)
            .border(.5.dp, Ink.Line.copy(alpha = .7f), RoundedCornerShape(20.dp))
            .padding(24.dp),
    ) {
        Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(64.dp).offset(x = (-10).dp))
        Spacer(Modifier.height(6.dp))
        Text("SHELFMARK", style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
        Spacer(Modifier.height(8.dp))
        Text(t("Find books without leaving Dandelion", "Encuentra libros sin salir de Dandelion"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
        Spacer(Modifier.height(10.dp))
        Text(
            t(
                "Connect your Shelfmark server to search metadata, pick native PDF or EPUB releases across Prowlarr, Soulseek, or IRC, monitor download errors, and send finished books straight into Calibre-Web-Automated.",
                "Conecta tu servidor Shelfmark para buscar metadatos, elegir versiones en PDF o EPUB en Prowlarr, Soulseek o IRC, supervisar errores de descarga y enviar los libros terminados directamente a Calibre-Web-Automated.",
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.Muted,
        )
        Spacer(Modifier.height(22.dp))
        val palette = LocalAppPalette.current
        Button(
            onClick = onConnect,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = palette.onAccent),
        ) {
            Text(t("Connect Shelfmark", "Conectar Shelfmark"))
            Spacer(Modifier.width(10.dp))
            Icon(Symbols.Forward, null, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ShelfmarkRecentSearches(
    recentQueries: List<String>,
    onSelectQuery: (String) -> Unit,
    onRemoveQuery: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t("Recent searches", "Búsquedas recientes"),
                style = MaterialTheme.typography.labelMedium,
                color = Ink.Muted,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Text(t("Clear", "Borrar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
            }
        }
        recentQueries.forEachIndexed { idx, q ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelectQuery(q) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Search, null, Modifier.size(16.dp), tint = Ink.Muted)
                Spacer(Modifier.width(12.dp))
                Text(
                    q,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onRemoveQuery(q) }) {
                    Icon(Symbols.Close, t("Remove recent search", "Quitar búsqueda reciente"), Modifier.size(15.dp), tint = Ink.Muted.copy(alpha = .75f))
                }
            }
            if (idx < recentQueries.lastIndex) {
                HorizontalDivider(thickness = .5.dp, color = Ink.Line.copy(alpha = .35f))
            }
        }
    }
}

@Composable
private fun ShelfmarkErrorSummaryStrip(
    errors: List<ShelfmarkDownloadItem>,
    onTryAnother: (ShelfmarkDownloadItem) -> Unit,
    onOpenActivity: () -> Unit,
) {
    val primary = errors.first()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenActivity)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 3.dp)
                .width(2.5.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Ink.Error),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (errors.size == 1) t("Download failed", "Error de descarga") else t("${errors.size} downloads failed", "${errors.size} descargas fallidas"),
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.Error,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    t("Activity", "Actividad"),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                )
            }
            Text(
                buildString {
                    append(primary.title)
                    if (primary.sourceLabel.isNotBlank()) append(" · ${primary.sourceLabel}")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                primary.statusMessage ?: t("Download failed. Try another source or provider.", "Error de descarga. Prueba con otra fuente o proveedor."),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Error.copy(alpha = .9f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    t("Try another release", "Probar otra versión"),
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.Accent,
                    modifier = Modifier.clickable { onTryAnother(primary) }.padding(vertical = 4.dp),
                )
                if (errors.size > 1) {
                    Text(
                        t("See all (${errors.size})", "Ver todo (${errors.size})"),
                        style = MaterialTheme.typography.labelMedium,
                        color = Ink.Muted,
                        modifier = Modifier.clickable(onClick = onOpenActivity).padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfmarkActiveSummaryStrip(
    active: List<ShelfmarkDownloadItem>,
    onOpenActivity: () -> Unit,
) {
    val current = active.first()
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenActivity)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (active.size == 1) "${current.bucket.localizedLabel()} · ${current.title}" else t("${active.size} downloading · ${current.title}", "${active.size} descargando · ${current.title}"),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            current.progress?.let { p ->
                Spacer(Modifier.width(8.dp))
                Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
            }
        }
        if (current.progress != null && current.progress > 0f) {
            LinearProgressIndicator(
                progress = { current.progress },
                modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                color = Ink.Warm,
                trackColor = Ink.Line.copy(alpha = .5f),
                drawStopIndicator = {},
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                color = Ink.Warm,
                trackColor = Ink.Line.copy(alpha = .5f),
            )
        }
    }
}

@Composable
private fun ShelfmarkCompletedSummaryLine(
    completedCount: Int,
    onOpenActivity: () -> Unit,
) {
    val label = if (completedCount == 1) t("1 book downloaded", "1 libro descargado") else t("$completedCount books downloaded", "$completedCount libros descargados")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenActivity)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Check, null, Modifier.size(14.dp), tint = Ink.Accent)
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Muted,
        )
    }
}

@Composable
private fun ShelfmarkBookTile(
    book: ShelfmarkBook,
    vm: ShelfmarkViewModel,
    downloadItem: ShelfmarkDownloadItem?,
    inLibrary: Boolean = false,
    onClick: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    val label = buildString {
        append(book.title)
        if (book.authorText.isNotBlank()) append(", ${book.authorText}")
        book.publishYear?.let { append(", $it") }
        if (inLibrary) append(tr(", in library", ", en la biblioteca", lang))
    }
    Column(
        Modifier
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label },
    ) {
        Box {
            ShelfmarkCover(
                coverUrl = book.coverUrl,
                title = book.title,
                vm = vm,
                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3),
            )
            if (inLibrary) {
                Surface(
                    color = Ink.Background.copy(alpha = .9f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                ) {
                    Text(
                        t("In library", "En la biblioteca"),
                        color = Ink.Accent,
                        fontSize = 9.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
                Surface(
                    Modifier.align(Alignment.BottomEnd).padding(6.dp).size(24.dp),
                    color = Ink.Background.copy(alpha = .9f),
                    shape = CircleShape,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, downloadItem.bucket.localizedLabel(), Modifier.size(13.dp), tint = badgeColor)
                    }
                }
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            book.title,
            color = Ink.Text,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (book.authorText.isNotBlank()) {
            Text(
                book.authorText,
                Modifier.padding(top = 3.dp),
                color = Ink.Muted,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val metaLine = listOfNotNull(
            book.publishYear?.toString(),
            book.ratingLabel?.substringBefore(" ")?.let { "★ $it" },
        ).joinToString(" · ")
        if (metaLine.isNotBlank()) {
            Text(
                metaLine,
                Modifier.padding(top = 3.dp),
                color = Ink.Accent.copy(alpha = .85f),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ShelfmarkCover(
    coverUrl: String?,
    title: String,
    vm: ShelfmarkViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var cachedFile by remember(coverUrl) { mutableStateOf<File?>(null) }
    var loaded by remember(coverUrl, cachedFile?.path) { mutableStateOf(false) }

    LaunchedEffect(coverUrl) {
        cachedFile = vm.loadCover(coverUrl)
    }

    val request = remember(cachedFile?.path, context) {
        ImageRequest.Builder(context)
            .data(cachedFile)
            .memoryCacheKey("shelfmark:${cachedFile?.path}")
            .crossfade(if (ValueAnimator.areAnimatorsEnabled()) 160 else 0)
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
                Modifier.fillMaxSize().padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(44.dp))
                if (coverUrl.isNullOrBlank()) {
                    Text(
                        title,
                        color = Ink.Text.copy(alpha = .8f),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Serif,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (cachedFile != null) {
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
}

@Composable
fun ShelfmarkReleasesSheet(
    ui: ShelfmarkReleasesUi,
    vm: ShelfmarkViewModel,
    libraryBooks: List<LibraryBook> = emptyList(),
    onOpenLibraryBook: (LibraryBook) -> Unit = {},
    onOpenActivity: () -> Unit,
    dismiss: () -> Unit,
) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    var showSynopsis by remember(ui.book.stableKey) { mutableStateOf(false) }
    val matchedLibraryBook = remember(libraryBooks, ui.book.title, ui.book.authors) {
        findMatchingLibraryBook(ui.book.title, ui.book.authors, libraryBooks)
    }
    val activeSourceDisplay = sources.firstOrNull { it.name == ui.selectedSource }?.displayName
        ?: ui.selectedSource.orEmpty()
    val filtered = remember(ui.releases, ui.formatFilter, ui.indexerFilter) { ui.filteredReleases }
    val formats = remember(ui.releases) { ui.availableFormats }
    val indexers = remember(ui.releases, ui.formatFilter) { ui.availableIndexers }

    ReaderSheet(dismiss = dismiss, fixedHeight = true) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            item(key = "book_header") {
                Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        ShelfmarkCover(
                            coverUrl = ui.book.coverUrl,
                            title = ui.book.title,
                            vm = vm,
                            modifier = Modifier.width(72.dp).height(108.dp),
                        )
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(
                                ui.book.title,
                                style = MaterialTheme.typography.headlineMedium,
                                fontSize = 23.sp,
                                lineHeight = 28.sp,
                                color = Ink.Text,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (ui.book.authorText.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    ui.book.authorText,
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ui.book.seriesLabel?.let { series ->
                                Spacer(Modifier.height(5.dp))
                                Text(series, color = Ink.Warm, style = MaterialTheme.typography.bodySmall)
                            }
                            val chips = listOfNotNull(
                                ui.book.publishYear?.toString(),
                                ui.book.ratingLabel?.let { "★ $it" },
                                ui.book.providerDisplayName.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            if (chips.isNotBlank()) {
                                Spacer(Modifier.height(5.dp))
                                Text(chips, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (matchedLibraryBook != null) {
                                Spacer(Modifier.height(8.dp))
                                Surface(
                                    onClick = { dismiss(); onOpenLibraryBook(matchedLibraryBook) },
                                    color = Ink.Accent.copy(alpha = .16f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(.5.dp, Ink.Accent.copy(alpha = .45f)),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(Symbols.Check, null, Modifier.size(13.dp), tint = Ink.Accent)
                                        Text(t("In library · Open", "En la biblioteca · Abrir"), color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }

                    if (!ui.book.description.isNullOrBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable { showSynopsis = !showSynopsis }
                                .padding(vertical = 4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    t("Synopsis", "Sinopsis"),
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Ink.Muted,
                                )
                                Icon(
                                    if (showSynopsis) Symbols.Up else Symbols.Down,
                                    if (showSynopsis) t("Collapse synopsis", "Contraer sinopsis") else t("Expand synopsis", "Desplegar sinopsis"),
                                    Modifier.size(16.dp),
                                    tint = Ink.Muted,
                                )
                            }
                            if (showSynopsis) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    ui.book.description.take(2_400),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink.Muted,
                                )
                            }
                        }
                    }
                }
            }

            ui.recovery?.let { rec ->
                item(key = "recovery_banner") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            Modifier
                                .padding(top = 2.dp)
                                .width(2.5.dp)
                                .height(46.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Ink.Error),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            val where = listOfNotNull(
                                rec.failedSource?.takeIf { it.isNotBlank() },
                                rec.failedIndexer?.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            Text(
                                if (where.isNotBlank()) t("Previous attempt failed on $where", "El intento anterior falló en $where") else t("Previous download failed", "La descarga anterior falló"),
                                style = MaterialTheme.typography.labelMedium,
                                color = Ink.Error,
                            )
                            if (!rec.failedMessage.isNullOrBlank()) {
                                Text(rec.failedMessage, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                            }
                            Text(
                                t(
                                    "Pick another provider below or switch to a different source tab.",
                                    "Elige otro proveedor abajo o cambia a otra pestaña de fuente.",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                        }
                    }
                }
            }

            // Source switcher tabs
            item(key = "source_switcher") {
                Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            t("RELEASE SOURCES", "FUENTES DE VERSIONES"),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Muted,
                            modifier = Modifier.weight(1f),
                        )
                        if (status.activeCount > 0 || status.errorCount > 0) {
                            TextButton(
                                onClick = { dismiss(); onOpenActivity() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    if (status.errorCount > 0) t("${status.errorCount} failed", "${status.errorCount} con error") else t("${status.activeCount} active", "${status.activeCount} activas"),
                                    color = if (status.errorCount > 0) Ink.Error else Ink.Warm,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        IconButton(onClick = vm::reloadReleases, enabled = !ui.loading, modifier = Modifier.size(48.dp)) {
                            Icon(Symbols.Refresh, t("Refresh releases", "Actualizar versiones"), Modifier.size(18.dp), tint = Ink.Muted)
                        }
                    }
                    if (sources.isEmpty()) {
                        Text(
                            t("No ebook release sources are enabled in Shelfmark.", "No hay fuentes de libros electrónicos activadas en Shelfmark."),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Error,
                        )
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(sources, key = { it.name }) { source ->
                                ShelfmarkPillChip(
                                    label = source.displayName,
                                    selected = ui.selectedSource == source.name,
                                    onSheet = true,
                                    onClick = { vm.selectReleaseSource(source.name) },
                                )
                            }
                        }
                    }
                }
            }

            // Format, sort & provider filter chips once releases load
            if (!ui.loading && ui.releases.isNotEmpty()) {
                item(key = "filters") {
                    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ShelfmarkReleaseSort.entries, key = { "sort_${it.name}" }) { sortOption ->
                                ShelfmarkFilterTag(
                                    label = sortOption.localizedLabel(),
                                    selected = ui.releaseSort == sortOption,
                                    highlight = sortOption == ShelfmarkReleaseSort.PDF_FIRST,
                                    onClick = { vm.setReleaseSort(sortOption) },
                                )
                            }
                        }
                        if (formats.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item(key = "fmt_all") {
                                    ShelfmarkFilterTag(
                                        label = t("All (${ui.releases.size})", "Todos (${ui.releases.size})"),
                                        selected = ui.formatFilter == ShelfmarkReleasesUi.ALL_FILTER,
                                        highlight = false,
                                        onClick = { vm.setFormatFilter(ShelfmarkReleasesUi.ALL_FILTER) },
                                    )
                                }
                                items(formats, key = { "fmt_$it" }) { fmt ->
                                    val count = ui.releases.count { it.displayFormat.ifBlank { "OTHER" } == fmt }
                                    ShelfmarkFilterTag(
                                        label = "$fmt ($count)",
                                        selected = ui.formatFilter == fmt,
                                        highlight = fmt == "PDF",
                                        onClick = { vm.setFormatFilter(fmt) },
                                    )
                                }
                            }
                        }
                        if (indexers.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item(key = "idx_all") {
                                    ShelfmarkFilterTag(
                                        label = t("All providers", "Todos los proveedores"),
                                        selected = ui.indexerFilter == ShelfmarkReleasesUi.ALL_FILTER,
                                        highlight = false,
                                        onClick = { vm.setIndexerFilter(ShelfmarkReleasesUi.ALL_FILTER) },
                                    )
                                }
                                items(indexers.take(15), key = { "idx_$it" }) { idx ->
                                    ShelfmarkFilterTag(
                                        label = idx,
                                        selected = ui.indexerFilter == idx,
                                        highlight = false,
                                        onClick = { vm.setIndexerFilter(idx) },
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
                            Modifier.fillMaxWidth().padding(vertical = 42.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = Ink.Accent, strokeWidth = 2.2.dp)
                            Text(
                                if (activeSourceDisplay.isNotBlank()) t("Searching $activeSourceDisplay…", "Buscando en $activeSourceDisplay…") else t("Searching releases…", "Buscando versiones…"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.Text,
                            )
                            Text(
                                t("Indexer and peer searches can take a few seconds.", "Las búsquedas en indexadores y pares pueden tardar unos segundos."),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                        }
                    }
                }

                ui.error != null -> {
                    item(key = "releases_error") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(t("Couldn't load releases from $activeSourceDisplay", "No se pudieron cargar versiones de $activeSourceDisplay"), style = MaterialTheme.typography.titleMedium, color = Ink.Error)
                            Text(ui.error, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                            Spacer(Modifier.height(2.dp))
                            Surface(
                                onClick = vm::reloadReleases,
                                color = Ink.Raised.copy(alpha = .7f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(.5.dp, Ink.Line),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Symbols.Refresh, null, Modifier.size(16.dp), tint = Ink.Accent)
                                    Text(t("Retry", "Reintentar"), color = Ink.Text, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }

                filtered.isEmpty() -> {
                    item(key = "releases_empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                if (ui.releases.isEmpty()) t("No releases on $activeSourceDisplay", "No hay versiones en $activeSourceDisplay") else t("No releases match this filter", "Ninguna versión coincide con este filtro"),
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
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    onClick = {
                                        vm.setFormatFilter(ShelfmarkReleasesUi.ALL_FILTER)
                                        vm.setIndexerFilter(ShelfmarkReleasesUi.ALL_FILTER)
                                    },
                                    color = Ink.Accent.copy(alpha = .16f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(.5.dp, Ink.Accent.copy(alpha = .45f)),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Symbols.Close, null, Modifier.size(15.dp), tint = Ink.Accent)
                                        Text(t("Clear filters", "Quitar filtros"), color = Ink.Accent, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            } else if (!ui.expandedSearch) {
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    onClick = vm::expandReleaseSearch,
                                    color = Ink.Accent.copy(alpha = .16f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(.5.dp, Ink.Accent.copy(alpha = .45f)),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Symbols.Search, null, Modifier.size(16.dp), tint = Ink.Accent)
                                        Text(t("Expand search", "Ampliar búsqueda"), color = Ink.Accent, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    item(key = "releases_top_divider") {
                        HorizontalDivider(
                            modifier = Modifier.padding(top = 4.dp),
                            thickness = .5.dp,
                            color = Ink.Line.copy(alpha = .35f),
                        )
                    }
                    itemsIndexed(filtered, key = { _, rel -> "${rel.source}:${rel.sourceId}" }) { idx, release ->
                        val live = status.byId[release.sourceId]
                        val isQueueing = ui.queueingReleaseId == release.sourceId
                        ShelfmarkReleaseRow(
                            release = release,
                            liveStatus = live,
                            queueing = isQueueing,
                            busyAny = ui.queueingReleaseId != null,
                            showDivider = idx < filtered.lastIndex,
                            onDownload = { vm.downloadRelease(release) },
                            onRetry = {
                                if (live != null && live.retryAvailable) vm.retryDownload(live.id)
                                else vm.downloadRelease(release)
                            },
                        )
                    }
                    if (!ui.expandedSearch) {
                        item(key = "expand_footer") {
                            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                                TextButton(onClick = vm::expandReleaseSearch) {
                                    Text(t("Not the right match? Expand search", "¿No es el resultado adecuado? Ampliar búsqueda"), color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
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
private fun ShelfmarkReleaseRow(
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

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .let { mod ->
                    if (canTapRow) mod.clickable(onClick = if (isFailed) onRetry else onDownload) else mod
                }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isFailed) {
                Box(
                    Modifier
                        .width(2.5.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Ink.Error),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                        Text("· FL", color = Ink.Accent.copy(alpha = .85f), style = MaterialTheme.typography.labelSmall)
                    }
                }

                Text(
                    release.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                val lang = LocalAppLanguage.current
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
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isFailed) {
                    Text(
                        liveStatus?.statusMessage ?: t("Failed — try another provider or switch sources.", "Error: prueba con otro proveedor o cambia de fuente."),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Error,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                } else if (isActive && !liveStatus?.statusMessage.isNullOrBlank()) {
                    Text(
                        liveStatus?.statusMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Warm,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            when {
                queueing -> Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Accent, strokeWidth = 2.dp)
                }

                isActive -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 40.dp)) {
                    val p = liveStatus?.progress
                    if (p != null && p > 0f) {
                        CircularProgressIndicator(
                            progress = { p },
                            modifier = Modifier.size(20.dp),
                            color = Ink.Warm,
                            trackColor = Ink.Line,
                            strokeWidth = 1.8.dp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    } else {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Warm, strokeWidth = 1.8.dp)
                    }
                }

                isComplete -> Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(Symbols.Check, t("Downloaded", "Descargado"), Modifier.size(19.dp), tint = Ink.Accent)
                }

                isFailed -> IconButton(onClick = onRetry, enabled = !busyAny, modifier = Modifier.size(40.dp)) {
                    Icon(Symbols.Refresh, t("Retry failed release", "Reintentar versión fallida"), Modifier.size(19.dp), tint = Ink.Error)
                }

                else -> IconButton(onClick = onDownload, enabled = !busyAny, modifier = Modifier.size(40.dp)) {
                    Icon(Symbols.Download, t("Download release", "Descargar versión"), Modifier.size(19.dp), tint = Ink.Accent)
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = .5.dp, color = Ink.Line.copy(alpha = .35f))
        }
    }
}

@Composable
fun ShelfmarkActivitySheet(
    vm: ShelfmarkViewModel,
    libraryBooks: List<LibraryBook> = emptyList(),
    librarySyncing: Boolean = false,
    onRefreshLibrary: () -> Unit = {},
    onOpenLibraryBook: (LibraryBook) -> Unit = {},
    onFallbackToSearch: () -> Unit,
    dismiss: () -> Unit,
) {
    val status by vm.status.collectAsStateWithLifecycle()
    val refreshing by vm.statusRefreshing.collectAsStateWithLifecycle()
    val statusError by vm.statusError.collectAsStateWithLifecycle()
    val busyIds by vm.busyDownloadIds.collectAsStateWithLifecycle()

    ReaderSheet(dismiss = dismiss, fixedHeight = true) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                t("Shelfmark activity", "Actividad de Shelfmark"),
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            if (status.items.any { it.bucket.isTerminal }) {
                TextButton(
                    onClick = vm::clearCompletedActivity,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(t("Clear finished", "Borrar completadas"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                }
            }
            IconButton(onClick = { vm.refreshStatus(manual = true) }, enabled = !refreshing) {
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                } else {
                    Icon(Symbols.Refresh, t("Refresh status", "Actualizar estado"), Modifier.size(20.dp), tint = Ink.Text)
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            if (statusError != null) {
                item(key = "status_error") {
                    Text(
                        statusError.orEmpty(),
                        color = Ink.Error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
            }

            if (status.isEmpty) {
                item(key = "activity_empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            t("No active downloads", "Sin descargas activas"),
                            style = MaterialTheme.typography.headlineMedium,
                            color = Ink.Text,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            t(
                                "Books you queue from Browse will appear here with live progress and any download errors.",
                                "Los libros que pongas en cola desde Explorar aparecerán aquí con su progreso en directo y cualquier error de descarga.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Muted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                if (status.errors.isNotEmpty()) {
                    item(key = "hdr_errors") {
                        Text(
                            t("NEEDS ATTENTION · ${status.errors.size}", "REQUIERE ATENCIÓN · ${status.errors.size}"),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Error,
                            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(status.errors, key = { _, it -> "err_${it.id}" }) { idx, item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            showDivider = idx < status.errors.lastIndex,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                        )
                    }
                }

                if (status.active.isNotEmpty()) {
                    item(key = "hdr_active") {
                        Text(
                            t("IN PROGRESS · ${status.active.size}", "EN CURSO · ${status.active.size}"),
                            Modifier.padding(top = if (status.errors.isNotEmpty()) 18.dp else 4.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Warm,
                        )
                    }
                    itemsIndexed(status.active, key = { _, it -> "act_${it.id}" }) { idx, item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            showDivider = idx < status.active.lastIndex,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                        )
                    }
                }

                if (status.completed.isNotEmpty()) {
                    item(key = "hdr_complete") {
                        Text(
                            t("COMPLETED · ${status.completed.size}", "COMPLETADAS · ${status.completed.size}"),
                            Modifier.padding(
                                top = if (status.errors.isNotEmpty() || status.active.isNotEmpty()) 18.dp else 4.dp,
                                bottom = 6.dp,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Accent,
                        )
                    }
                    itemsIndexed(status.completed, key = { _, it -> "cmp_${it.id}" }) { idx, item ->
                        val matchedBook = remember(libraryBooks, item.title, item.author) {
                            val authors = item.author.split(",", "&").map { it.trim() }.filter { it.isNotBlank() }
                            findMatchingLibraryBook(item.title, authors, libraryBooks)
                        }
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            showDivider = idx < status.completed.lastIndex,
                            matchedLibraryBook = matchedBook,
                            librarySyncing = librarySyncing,
                            onOpenInLibrary = matchedBook?.let { b -> { dismiss(); onOpenLibraryBook(b) } },
                            onRefreshLibrary = onRefreshLibrary,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                        )
                    }
                }

                if (status.cancelled.isNotEmpty()) {
                    item(key = "hdr_cancelled") {
                        Text(
                            t("CANCELLED · ${status.cancelled.size}", "CANCELADAS · ${status.cancelled.size}"),
                            Modifier.padding(top = 18.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Muted,
                        )
                    }
                    itemsIndexed(status.cancelled, key = { _, it -> "cnc_${it.id}" }) { idx, item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            showDivider = idx < status.cancelled.lastIndex,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfmarkActivityRow(
    item: ShelfmarkDownloadItem,
    vm: ShelfmarkViewModel,
    busy: Boolean,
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

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (isError) {
                Box(
                    Modifier
                        .padding(top = 2.dp)
                        .width(2.5.dp)
                        .height(64.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Ink.Error),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    ShelfmarkCover(
                        coverUrl = item.previewUrl,
                        title = item.title,
                        vm = vm,
                        modifier = Modifier.width(44.dp).height(64.dp),
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.Text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.author.isNotBlank()) {
                            Text(
                                item.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val meta = listOfNotNull(
                            item.sourceLabel.takeIf { it.isNotBlank() },
                            item.format?.uppercase(),
                            item.size,
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                    }
                }

                if (isActive) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            item.statusMessage?.takeIf { it.isNotBlank() } ?: item.bucket.localizedLabel(),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Warm,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        item.progress?.let { p ->
                            Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                        }
                    }
                    if (item.progress != null && item.progress > 0f) {
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                            color = Ink.Warm,
                            trackColor = Ink.Line.copy(alpha = .5f),
                            drawStopIndicator = {},
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)),
                            color = Ink.Warm,
                            trackColor = Ink.Line.copy(alpha = .5f),
                        )
                    }
                }

                if (isError) {
                    Text(
                        item.statusMessage ?: t("Download failed without a detailed error message.", "La descarga ha fallado sin un mensaje de error detallado."),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Error,
                    )
                }

                if (isComplete) {
                    Text(
                        if (matchedLibraryBook != null) t("Ready in your Calibre-Web library.", "Listo en tu biblioteca de Calibre-Web.")
                        else if (librarySyncing) t("Syncing your Calibre-Web library…", "Sincronizando tu biblioteca de Calibre-Web…")
                        else t("Delivered to ingest · Calibre-Web-Automated will add it to your library.", "Enviado a importación · Calibre-Web-Automated lo añadirá a tu biblioteca."),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (matchedLibraryBook != null) Ink.Accent else Ink.Muted,
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when {
                        isError -> {
                            TextButton(
                                onClick = onTryAnother,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Try another release", "Probar otra versión"), style = MaterialTheme.typography.labelMedium, color = Ink.Error)
                            }
                            if (item.retryAvailable) {
                                TextButton(
                                    onClick = onRetry,
                                    enabled = !busy,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                ) {
                                    Text(t("Retry", "Reintentar"), style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = onDismiss,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            }
                        }

                        isActive -> {
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = onCancel,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Cancel", "Cancelar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            }
                        }

                        isComplete -> {
                            if (onOpenInLibrary != null) {
                                TextButton(
                                    onClick = onOpenInLibrary,
                                    enabled = !busy,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                ) {
                                    Text(t("Open in Library", "Abrir en Biblioteca"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                                }
                            } else {
                                TextButton(
                                    onClick = onRefreshLibrary,
                                    enabled = !busy && !librarySyncing,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                ) {
                                    Text(if (librarySyncing) t("Syncing…", "Sincronizando…") else t("Sync library", "Sincronizar biblioteca"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = onDismiss,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            }
                        }

                        else -> {
                            TextButton(
                                onClick = onTryAnother,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Try another release", "Probar otra versión"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = onDismiss,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(t("Dismiss", "Descartar"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            }
                        }
                    }
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = .5.dp, color = Ink.Line.copy(alpha = .35f))
        }
    }
}

@Composable
private fun ShelfmarkPillChip(
    label: String,
    selected: Boolean,
    onSheet: Boolean = false,
    onClick: () -> Unit,
) {
    val container = when {
        selected -> Ink.Accent.copy(alpha = .18f)
        onSheet -> Ink.Raised.copy(alpha = .55f)
        else -> Ink.Surface
    }
    val border = if (selected) Ink.Accent.copy(alpha = .5f) else Ink.Line.copy(alpha = .6f)
    Surface(
        onClick = onClick,
        color = container,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(.5.dp, border),
        modifier = Modifier.heightIn(min = 40.dp).semantics { this.selected = selected },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
            Text(
                label,
                color = if (selected) Ink.Accent else Ink.Text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ShelfmarkFilterTag(
    label: String,
    selected: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
) {
    val bg = when {
        selected -> Ink.Accent.copy(alpha = .18f)
        else -> Ink.Raised.copy(alpha = .35f)
    }
    val border = when {
        selected -> Ink.Accent.copy(alpha = .5f)
        highlight -> Ink.Accent.copy(alpha = .4f)
        else -> Ink.Line.copy(alpha = .55f)
    }
    val fg = when {
        selected -> Ink.Accent
        highlight -> Ink.Accent
        else -> Ink.Muted
    }
    Surface(
        onClick = onClick,
        color = bg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(.5.dp, border),
        modifier = Modifier.heightIn(min = 38.dp).semantics { this.selected = selected },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
            Text(
                label,
                color = fg,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
