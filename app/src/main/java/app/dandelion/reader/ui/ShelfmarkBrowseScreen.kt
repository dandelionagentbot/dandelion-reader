package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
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
    onSettings: () -> Unit,
    onConnectShelfmark: () -> Unit,
    onRefreshLibrary: () -> Unit,
    onOpenLibraryTab: () -> Unit,
    onSwitchMode: ((AppMode) -> Unit)? = null,
) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val statusError by vm.statusError.collectAsStateWithLifecycle()
    val statusRefreshing by vm.statusRefreshing.collectAsStateWithLifecycle()
    val searchUi by vm.searchUi.collectAsStateWithLifecycle()
    val recentQueries by vm.recentQueries.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val pullState = rememberPullToRefreshState()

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
                    bottom = insets.calculateBottomPadding() + 28.dp,
                ),
        ) {
            AppScreenHeader(
                title = "Browse",
                activeMode = AppMode.BOOKS,
                onSwitchMode = onSwitchMode,
                trailingActions = {
                    IconButton(onSettings) {
                        Icon(Symbols.Settings, "Settings", tint = Ink.Text, modifier = Modifier.size(22.dp))
                    }
                },
            )
            Spacer(Modifier.height(28.dp))
            ShelfmarkOnboardingCard(onConnect = onConnectShelfmark)
        }
        return
    }

    val sortOptions = config?.sortOptions ?: ShelfmarkConfig.defaultSortOptions
    val gridState = rememberLazyGridState()

    PullToRefreshBox(
        isRefreshing = statusRefreshing || (searchUi.loading && searchUi.books.isNotEmpty()),
        onRefresh = vm::refreshBrowse,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = statusRefreshing || (searchUi.loading && searchUi.books.isNotEmpty()),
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
                bottom = insets.calculateBottomPadding() + 28.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item(key = "heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                Column(Modifier.fillMaxWidth()) {
                    AppScreenHeader(
                        title = "Browse",
                        activeMode = AppMode.BOOKS,
                        onSwitchMode = onSwitchMode,
                        leadingActions = {
                            IconButton(onClick = vm::openActivitySheet) {
                                Box {
                                    Icon(
                                        Symbols.Download,
                                        "Shelfmark activity",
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
                                Icon(Symbols.Settings, "Settings", tint = Ink.Text, modifier = Modifier.size(22.dp))
                            }
                        },
                    )
                    Spacer(Modifier.height(16.dp))
                    SearchField(
                        state = vm.searchState,
                        placeholder = "Search books via Shelfmark",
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
                                    "Search Shelfmark",
                                    Modifier.size(20.dp),
                                    tint = if (vm.searchState.text.isNotBlank()) Ink.Accent else Ink.Muted.copy(alpha = .5f),
                                )
                            }
                        },
                    )
                }
            }

            if (status.errorCount > 0 || status.activeCount > 0 || status.completed.isNotEmpty() || statusError != null) {
                item(key = "activity_banner", span = { GridItemSpan(maxLineSpan) }, contentType = "activity_banner") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (status.errorCount > 0) {
                            ShelfmarkErrorSummaryCard(
                                errors = status.errors,
                                onTryAnother = { item -> vm.tryAnotherRelease(item) },
                                onOpenActivity = vm::openActivitySheet,
                            )
                        }
                        if (status.activeCount > 0) {
                            ShelfmarkActiveSummaryCard(
                                active = status.active,
                                onOpenActivity = vm::openActivitySheet,
                            )
                        } else if (status.errorCount == 0 && status.completed.isNotEmpty()) {
                            ShelfmarkCompletedSummaryCard(
                                completed = status.completed,
                                onRefreshLibrary = {
                                    onRefreshLibrary()
                                    onOpenLibraryTab()
                                },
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
                                TextButton(onClick = vm::refreshStatus) { Text("Retry") }
                            }
                        }
                    }
                }
            }

            if (searchUi.hasSearched) {
                item(key = "sort_row", span = { GridItemSpan(maxLineSpan) }, contentType = "sort_row") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(sortOptions, key = { it.value }) { option ->
                                val selected = searchUi.sort == option.value
                                ShelfmarkPillChip(
                                    label = option.label,
                                    selected = selected,
                                    onClick = { vm.setSort(option.value) },
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (searchUi.loading && searchUi.books.isEmpty()) "Searching…" else "Search results",
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Text,
                            )
                            Spacer(Modifier.weight(1f))
                            if (!searchUi.loading && searchUi.totalFound > 0) {
                                Text(
                                    "${searchUi.totalFound} found",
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
                    item(key = "discover_prompt", span = { GridItemSpan(maxLineSpan) }, contentType = "discover_prompt") {
                        ShelfmarkDiscoverPrompt(
                            serverName = connection?.displayName.orEmpty(),
                            sources = sources,
                            recentQueries = recentQueries,
                            onSelectQuery = { q -> vm.submitSearch(q) },
                            onOpenActivity = vm::openActivitySheet,
                            hasActivity = !status.isEmpty,
                        )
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
                            Text("Searching Shelfmark…", style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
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
                            Text("Search failed", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Text(searchUi.error.orEmpty(), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = { vm.submitSearch() },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(.5.dp, Ink.Line),
                            ) {
                                Text("Try again", color = Ink.Accent)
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
                            Text("No books found", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Try a different title, author, or ISBN.",
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                else -> {
                    items(searchUi.books, key = { it.stableKey }, contentType = { "shelfmark_book" }) { book ->
                        val bookDownloadStatus = remember(status.items, book.title, book.providerId) {
                            status.items.firstOrNull { item ->
                                (!item.providerId.isNullOrBlank() && item.providerId == book.providerId) ||
                                    item.title.equals(book.title, ignoreCase = true)
                            }
                        }
                        ShelfmarkBookTile(
                            book = book,
                            vm = vm,
                            downloadItem = bookDownloadStatus,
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
                                        Text("Load more results")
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
        Text("Find books without leaving Dandelion", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
        Spacer(Modifier.height(10.dp))
        Text(
            "Connect your Shelfmark server to search metadata, pick native PDF or EPUB releases across Prowlarr, Soulseek, or IRC, monitor download errors, and send finished books straight into Calibre-Web-Automated.",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.Muted,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onConnect,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.Background),
        ) {
            Text("Connect Shelfmark")
            Spacer(Modifier.width(10.dp))
            Icon(Symbols.Forward, null, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ShelfmarkDiscoverPrompt(
    serverName: String,
    sources: List<ShelfmarkReleaseSource>,
    recentQueries: List<String>,
    onSelectQuery: (String) -> Unit,
    onOpenActivity: () -> Unit,
    hasActivity: Boolean,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Ink.Surface)
                .border(.5.dp, Ink.Line.copy(alpha = .6f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Ready to search",
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
            )
            Text(
                "Search by title, author, or series. Native PDF releases and EPUBs (auto-converted by CWA) will appear under each book.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.Muted,
            )
            if (sources.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sources.forEach { src ->
                        Surface(
                            color = Ink.Raised,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .7f)),
                        ) {
                            Text(
                                src.displayName,
                                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
            if (serverName.isNotBlank()) {
                Text(
                    "Connected to $serverName",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted.copy(alpha = .85f),
                )
            }
        }

        if (recentQueries.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Recent searches", style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recentQueries.forEach { q ->
                        ShelfmarkPillChip(label = q, selected = false, onClick = { onSelectQuery(q) })
                    }
                }
            }
        }

        if (hasActivity) {
            OutlinedButton(
                onClick = onOpenActivity,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(.5.dp, Ink.Line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Accent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Symbols.Download, null, Modifier.size(17.dp), tint = Ink.Accent)
                Spacer(Modifier.width(8.dp))
                Text("View Shelfmark activity")
            }
        }
    }
}

@Composable
private fun ShelfmarkErrorSummaryCard(
    errors: List<ShelfmarkDownloadItem>,
    onTryAnother: (ShelfmarkDownloadItem) -> Unit,
    onOpenActivity: () -> Unit,
) {
    val palette = LocalAppPalette.current
    val primary = errors.first()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.errorContainer)
            .border(.75.dp, Ink.Error.copy(alpha = .55f), RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenActivity)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (errors.size == 1) "DOWNLOAD FAILED" else "${errors.size} DOWNLOADS FAILED",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.4.sp,
                color = Ink.Error,
                modifier = Modifier.weight(1f),
            )
            Text("Activity", style = MaterialTheme.typography.labelMedium, color = Ink.Error)
            Spacer(Modifier.width(4.dp))
            Icon(Symbols.Forward, null, Modifier.size(14.dp), tint = Ink.Error)
        }
        Text(
            primary.title,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (primary.sourceLabel.isNotBlank()) {
            Text(
                primary.sourceLabel,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            primary.statusMessage ?: "Download failed. Try another source or provider.",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Error,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onTryAnother(primary) },
                shape = RoundedCornerShape(11.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Error, contentColor = palette.onError),
            ) {
                Text("Try another release", style = MaterialTheme.typography.labelMedium)
            }
            if (errors.size > 1) {
                OutlinedButton(
                    onClick = onOpenActivity,
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    border = BorderStroke(.5.dp, Ink.Error.copy(alpha = .5f)),
                ) {
                    Text("See all (${errors.size})", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                }
            }
        }
    }
}

@Composable
private fun ShelfmarkActiveSummaryCard(
    active: List<ShelfmarkDownloadItem>,
    onOpenActivity: () -> Unit,
) {
    val current = active.first()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.Surface)
            .border(.5.dp, Ink.Warm.copy(alpha = .45f), RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenActivity)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (active.size == 1) current.bucket.label.uppercase() else "${active.size} IN PROGRESS",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.4.sp,
                color = Ink.Warm,
                modifier = Modifier.weight(1f),
            )
            current.progress?.let { p ->
                Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
            }
        }
        Text(
            current.title,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val detail = listOfNotNull(
            current.sourceLabel.takeIf { it.isNotBlank() },
            current.statusMessage?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        if (detail.isNotBlank()) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (current.progress != null && current.progress > 0f) {
            LinearProgressIndicator(
                progress = { current.progress },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = Ink.Warm,
                trackColor = Ink.Line,
                drawStopIndicator = {},
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = Ink.Warm,
                trackColor = Ink.Line,
            )
        }
    }
}

@Composable
private fun ShelfmarkCompletedSummaryCard(
    completed: List<ShelfmarkDownloadItem>,
    onRefreshLibrary: () -> Unit,
    onOpenActivity: () -> Unit,
) {
    val latest = completed.first()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.Surface)
            .border(.5.dp, Ink.Accent.copy(alpha = .4f), RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenActivity)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Check, null, Modifier.size(18.dp), tint = Ink.Accent)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (completed.size == 1) latest.title else "${completed.size} books downloaded",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Sent to Calibre-Web-Automated",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
            )
        }
        TextButton(onClick = onRefreshLibrary) {
            Text("Library", color = Ink.Accent)
        }
    }
}

@Composable
private fun ShelfmarkBookTile(
    book: ShelfmarkBook,
    vm: ShelfmarkViewModel,
    downloadItem: ShelfmarkDownloadItem?,
    onClick: () -> Unit,
) {
    val label = buildString {
        append(book.title)
        if (book.authorText.isNotBlank()) append(", ${book.authorText}")
        book.publishYear?.let { append(", $it") }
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
                        Icon(icon, downloadItem.bucket.label, Modifier.size(13.dp), tint = badgeColor)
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
            .clip(RoundedCornerShape(5.dp))
            .background(Ink.Raised)
            .border(.5.dp, Ink.Line.copy(alpha = .55f), RoundedCornerShape(5.dp)),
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
    onOpenActivity: () -> Unit,
    dismiss: () -> Unit,
) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val palette = LocalAppPalette.current
    var showSynopsis by remember(ui.book.stableKey) { mutableStateOf(false) }
    val activeSourceDisplay = sources.firstOrNull { it.name == ui.selectedSource }?.displayName
        ?: ui.selectedSource.orEmpty()
    val filtered = remember(ui.releases, ui.formatFilter, ui.indexerFilter) { ui.filteredReleases }
    val formats = remember(ui.releases) { ui.availableFormats }
    val indexers = remember(ui.releases, ui.formatFilter) { ui.availableIndexers }

    ReaderSheet(dismiss = dismiss, fixedHeight = true) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "book_header") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        }
                    }

                    if (!ui.book.description.isNullOrBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Ink.Raised.copy(alpha = .45f))
                                .clickable { showSynopsis = !showSynopsis }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Synopsis",
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Ink.Muted,
                                )
                                Icon(
                                    if (showSynopsis) Symbols.Up else Symbols.Down,
                                    if (showSynopsis) "Collapse synopsis" else "Expand synopsis",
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
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.errorContainer)
                            .border(.75.dp, Ink.Error.copy(alpha = .55f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val where = listOfNotNull(
                            rec.failedSource?.takeIf { it.isNotBlank() },
                            rec.failedIndexer?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        Text(
                            if (where.isNotBlank()) "Previous attempt failed on $where" else "Previous download failed",
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Error,
                        )
                        if (!rec.failedMessage.isNullOrBlank()) {
                            Text(rec.failedMessage, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                        }
                        Text(
                            "Pick another provider below or switch to a different source tab.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                        )
                    }
                }
            }

            // Source switcher tabs
            item(key = "source_switcher") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("RELEASE SOURCES", style = MaterialTheme.typography.labelSmall, letterSpacing = 1.6.sp, color = Ink.Muted, modifier = Modifier.weight(1f))
                        if (status.activeCount > 0 || status.errorCount > 0) {
                            TextButton(
                                onClick = { dismiss(); onOpenActivity() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    if (status.errorCount > 0) "${status.errorCount} failed" else "${status.activeCount} active",
                                    color = if (status.errorCount > 0) Ink.Error else Ink.Warm,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        IconButton(onClick = vm::reloadReleases, enabled = !ui.loading, modifier = Modifier.size(34.dp)) {
                            Icon(Symbols.Refresh, "Refresh releases", Modifier.size(18.dp), tint = Ink.Muted)
                        }
                    }
                    if (sources.isEmpty()) {
                        Text(
                            "No ebook release sources are enabled in Shelfmark.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Error,
                        )
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(sources, key = { it.name }) { source ->
                                ShelfmarkPillChip(
                                    label = source.displayName,
                                    selected = ui.selectedSource == source.name,
                                    onClick = { vm.selectReleaseSource(source.name) },
                                )
                            }
                        }
                    }
                }
            }

            // Format & provider filter chips once releases load
            if (!ui.loading && ui.releases.isNotEmpty()) {
                item(key = "filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (formats.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item(key = "fmt_all") {
                                    ShelfmarkFilterTag(
                                        label = "All (${ui.releases.size})",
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
                                        label = "All providers",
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
                                if (activeSourceDisplay.isNotBlank()) "Searching $activeSourceDisplay…" else "Searching releases…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.Text,
                            )
                            Text(
                                "Indexer and peer searches can take a few seconds.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                        }
                    }
                }

                ui.error != null -> {
                    item(key = "releases_error") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.errorContainer)
                                .border(.5.dp, Ink.Error.copy(alpha = .5f), RoundedCornerShape(14.dp))
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Couldn't load releases from $activeSourceDisplay", style = MaterialTheme.typography.titleMedium, color = Ink.Error)
                            Text(ui.error, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = vm::reloadReleases,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(.5.dp, Ink.Error.copy(alpha = .6f)),
                                ) {
                                    Text("Retry", color = Ink.Text)
                                }
                                val otherSource = sources.firstOrNull { it.name != ui.selectedSource }
                                if (otherSource != null) {
                                    Button(
                                        onClick = { vm.selectReleaseSource(otherSource.name) },
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = palette.onAccent),
                                    ) {
                                        Text("Try ${otherSource.displayName}")
                                    }
                                }
                            }
                        }
                    }
                }

                filtered.isEmpty() -> {
                    item(key = "releases_empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                if (ui.releases.isEmpty()) "No releases on $activeSourceDisplay" else "No releases match this filter",
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Text,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (ui.releases.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = {
                                            vm.setFormatFilter(ShelfmarkReleasesUi.ALL_FILTER)
                                            vm.setIndexerFilter(ShelfmarkReleasesUi.ALL_FILTER)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(.5.dp, Ink.Line),
                                    ) {
                                        Text("Clear filters", color = Ink.Accent)
                                    }
                                } else if (!ui.expandedSearch) {
                                    OutlinedButton(
                                        onClick = vm::expandReleaseSearch,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(.5.dp, Ink.Line),
                                    ) {
                                        Text("Expand search", color = Ink.Accent)
                                    }
                                }
                                val otherSource = sources.firstOrNull { it.name != ui.selectedSource }
                                if (otherSource != null) {
                                    Button(
                                        onClick = { vm.selectReleaseSource(otherSource.name) },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = palette.onAccent),
                                    ) {
                                        Text("Switch to ${otherSource.displayName}")
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    items(filtered, key = { it.sourceId }) { release ->
                        val live = status.byId[release.sourceId]
                        val isQueueing = ui.queueingReleaseId == release.sourceId
                        ShelfmarkReleaseRow(
                            release = release,
                            liveStatus = live,
                            queueing = isQueueing,
                            busyAny = ui.queueingReleaseId != null,
                            onDownload = { vm.downloadRelease(release) },
                            onRetry = { live?.let { vm.retryDownload(it.id) } ?: vm.downloadRelease(release) },
                        )
                    }
                    if (!ui.expandedSearch) {
                        item(key = "expand_footer") {
                            Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                                TextButton(onClick = vm::expandReleaseSearch) {
                                    Text("Not the right match? Expand search", color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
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
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = LocalAppPalette.current
    val isFailed = liveStatus?.bucket == ShelfmarkQueueBucket.ERROR
    val isComplete = liveStatus?.bucket == ShelfmarkQueueBucket.COMPLETE
    val isActive = liveStatus?.bucket?.isActive == true

    val containerColor = when {
        isFailed -> palette.errorContainer.copy(alpha = .75f)
        isComplete -> Ink.Raised.copy(alpha = .65f)
        else -> Ink.Raised.copy(alpha = .45f)
    }
    val borderColor = when {
        isFailed -> Ink.Error.copy(alpha = .65f)
        isActive -> Ink.Warm.copy(alpha = .55f)
        isComplete -> Ink.Accent.copy(alpha = .5f)
        else -> Ink.Line.copy(alpha = .55f)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .border(.6.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                // Badges row: Format + Provider/Indexer + Freeleech
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (release.displayFormat.isNotBlank()) {
                        val fmtBg = if (release.isPdf) Ink.Accent.copy(alpha = .2f) else Ink.Warm.copy(alpha = .16f)
                        val fmtFg = if (release.isPdf) Ink.Accent else Ink.Warm
                        Surface(color = fmtBg, shape = RoundedCornerShape(6.dp)) {
                            Text(
                                if (release.isPdf) "PDF · Native" else release.displayFormat,
                                Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                color = fmtFg,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (!release.indexer.isNullOrBlank()) {
                        Text(
                            release.indexer,
                            color = Ink.Text,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (release.freeleech) {
                        Surface(color = Ink.Accent.copy(alpha = .14f), shape = RoundedCornerShape(6.dp)) {
                            Text(
                                "FL",
                                Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }

                // Release title
                Text(
                    release.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                // Stats row: size, seeders / slot availability, file count, language
                val statsParts = buildList {
                    release.size?.takeIf { it.isNotBlank() }?.let(::add)
                    if (release.seeders != null) {
                        add("${release.seeders} seeders")
                    } else if (!release.availability.isNullOrBlank()) {
                        add(release.availability)
                    } else if (release.hasFreeSlot == true) {
                        add("Free slot")
                    } else if (release.queueLength != null && release.queueLength > 0) {
                        add("Queue ${release.queueLength}")
                    }
                    release.fileCount?.takeIf { it > 1 }?.let { add("$it files") }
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
            }

            Spacer(Modifier.width(10.dp))

            when {
                queueing -> Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Ink.Accent, strokeWidth = 2.dp)
                }

                isActive -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val p = liveStatus?.progress
                    if (p != null && p > 0f) {
                        CircularProgressIndicator(
                            progress = { p },
                            modifier = Modifier.size(22.dp),
                            color = Ink.Warm,
                            trackColor = Ink.Line,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text("${(p * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    } else {
                        CircularProgressIndicator(Modifier.size(20.dp), color = Ink.Warm, strokeWidth = 2.dp)
                        Spacer(Modifier.height(2.dp))
                        Text(liveStatus?.bucket?.label.orEmpty(), style = MaterialTheme.typography.labelSmall, color = Ink.Warm)
                    }
                }

                isComplete -> Surface(
                    Modifier.size(38.dp),
                    color = Ink.Accent.copy(alpha = .16f),
                    shape = CircleShape,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Symbols.Check, "Downloaded", Modifier.size(18.dp), tint = Ink.Accent)
                    }
                }

                isFailed -> FilledTonalIconButton(
                    onClick = onRetry,
                    enabled = !busyAny,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Ink.Error.copy(alpha = .2f),
                        contentColor = Ink.Error,
                    ),
                ) {
                    Icon(Symbols.Refresh, "Retry failed release", Modifier.size(18.dp))
                }

                else -> FilledTonalIconButton(
                    onClick = onDownload,
                    enabled = !busyAny,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Ink.Accent.copy(alpha = .16f),
                        contentColor = Ink.Accent,
                    ),
                ) {
                    Icon(Symbols.Download, "Download release", Modifier.size(18.dp))
                }
            }
        }

        if (isFailed) {
            Text(
                liveStatus?.statusMessage ?: "Failed — try another provider or switch sources.",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Error,
            )
        } else if (isActive && !liveStatus?.statusMessage.isNullOrBlank()) {
            Text(
                liveStatus?.statusMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Warm,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ShelfmarkActivitySheet(
    vm: ShelfmarkViewModel,
    onRefreshLibrary: () -> Unit,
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
                "Shelfmark activity",
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = vm::refreshStatus, enabled = !refreshing) {
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                } else {
                    Icon(Symbols.Refresh, "Refresh status", Modifier.size(20.dp), tint = Ink.Text)
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (statusError != null) {
                item(key = "status_error") {
                    Text(statusError.orEmpty(), color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (status.isEmpty) {
                item(key = "activity_empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("No active downloads", style = MaterialTheme.typography.headlineMedium, color = Ink.Text, textAlign = TextAlign.Center)
                        Text(
                            "Books you queue from Browse will appear here with live progress and any download errors.",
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
                            "NEEDS ATTENTION · ${status.errors.size}",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Error,
                        )
                    }
                    items(status.errors, key = { "err_${it.id}" }) { item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                            onRefreshLibrary = onRefreshLibrary,
                        )
                    }
                }

                if (status.active.isNotEmpty()) {
                    item(key = "hdr_active") {
                        Text(
                            "IN PROGRESS · ${status.active.size}",
                            Modifier.padding(top = if (status.errors.isNotEmpty()) 6.dp else 0.dp),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Warm,
                        )
                    }
                    items(status.active, key = { "act_${it.id}" }) { item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                            onRefreshLibrary = onRefreshLibrary,
                        )
                    }
                }

                if (status.completed.isNotEmpty()) {
                    item(key = "hdr_complete") {
                        Text(
                            "COMPLETED · ${status.completed.size}",
                            Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Accent,
                        )
                    }
                    items(status.completed, key = { "cmp_${it.id}" }) { item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                            onRefreshLibrary = onRefreshLibrary,
                        )
                    }
                }

                if (status.cancelled.isNotEmpty()) {
                    item(key = "hdr_cancelled") {
                        Text(
                            "CANCELLED · ${status.cancelled.size}",
                            Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.6.sp,
                            color = Ink.Muted,
                        )
                    }
                    items(status.cancelled, key = { "cnc_${it.id}" }) { item ->
                        ShelfmarkActivityRow(
                            item = item,
                            vm = vm,
                            busy = item.id in busyIds,
                            onTryAnother = { vm.tryAnotherRelease(item, onFallbackToSearch) },
                            onRetry = { vm.retryDownload(item.id) },
                            onCancel = { vm.cancelDownload(item.id) },
                            onDismiss = { vm.dismissActivity(item.id) },
                            onRefreshLibrary = onRefreshLibrary,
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
    onTryAnother: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onRefreshLibrary: () -> Unit,
) {
    val palette = LocalAppPalette.current
    val isError = item.bucket == ShelfmarkQueueBucket.ERROR
    val isActive = item.bucket.isActive
    val isComplete = item.bucket == ShelfmarkQueueBucket.COMPLETE

    val bg = when {
        isError -> palette.errorContainer
        else -> Ink.Raised.copy(alpha = .55f)
    }
    val border = when {
        isError -> Ink.Error.copy(alpha = .6f)
        isActive -> Ink.Warm.copy(alpha = .45f)
        isComplete -> Ink.Accent.copy(alpha = .4f)
        else -> Ink.Line.copy(alpha = .5f)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(.6.dp, border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            ShelfmarkCover(
                coverUrl = item.previewUrl,
                title = item.title,
                vm = vm,
                modifier = Modifier.width(46.dp).height(68.dp),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
                    item.statusMessage?.takeIf { it.isNotBlank() } ?: item.bucket.label,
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
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = Ink.Warm,
                    trackColor = Ink.Line,
                    drawStopIndicator = {},
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = Ink.Warm,
                    trackColor = Ink.Line,
                )
            }
        }

        if (isError) {
            Text(
                item.statusMessage ?: "Download failed without a detailed error message.",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Error,
            )
        }

        if (isComplete) {
            Text(
                "Delivered to ingest · Calibre-Web-Automated will convert and add it to your library.",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                isError -> {
                    Button(
                        onClick = onTryAnother,
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Error, contentColor = palette.onError),
                    ) {
                        Text("Try another release", style = MaterialTheme.typography.labelMedium)
                    }
                    if (item.retryAvailable) {
                        OutlinedButton(
                            onClick = onRetry,
                            enabled = !busy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            border = BorderStroke(.5.dp, Ink.Error.copy(alpha = .5f)),
                        ) {
                            Text("Retry", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Dismiss", style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    }
                }

                isActive -> {
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(.5.dp, Ink.Line),
                    ) {
                        Text("Cancel", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                    }
                }

                isComplete -> {
                    OutlinedButton(
                        onClick = onRefreshLibrary,
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(.5.dp, Ink.Accent.copy(alpha = .5f)),
                    ) {
                        Text("Refresh library", style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Dismiss", style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    }
                }

                else -> {
                    OutlinedButton(
                        onClick = onTryAnother,
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(.5.dp, Ink.Line),
                    ) {
                        Text("Try another release", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Dismiss", style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfmarkPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalAppPalette.current
    Surface(
        color = if (selected) Ink.Accent else Ink.Raised,
        shape = RoundedCornerShape(12.dp),
        border = if (selected) null else BorderStroke(.5.dp, Ink.Line.copy(alpha = .7f)),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected },
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            color = if (selected) palette.onAccent else Ink.Text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShelfmarkFilterTag(
    label: String,
    selected: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalAppPalette.current
    val bg = when {
        selected -> Ink.Accent
        highlight -> Ink.Accent.copy(alpha = .14f)
        else -> Ink.Surface
    }
    val fg = when {
        selected -> palette.onAccent
        highlight -> Ink.Accent
        else -> Ink.Muted
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(9.dp),
        border = if (selected) null else BorderStroke(.5.dp, if (highlight) Ink.Accent.copy(alpha = .45f) else Ink.Line.copy(alpha = .7f)),
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
