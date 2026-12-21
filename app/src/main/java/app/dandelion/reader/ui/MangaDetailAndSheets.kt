package app.dandelion.reader.ui

import android.Manifest
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MangaSeriesDetailScreen(
    vm: MangaViewModel,
    allCategories: List<MangaCategoryEntity>,
    onBack: () -> Unit,
) {
    val detail by vm.detailUi.collectAsStateWithLifecycle()
    val detailRefreshing by vm.detailRefreshing.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val downloadProgress by vm.downloadProgress.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val series = detail.series
    val pullState = rememberSmoothPullToRefreshState(
        isRefreshing = detailRefreshing,
        isRefreshingNow = { vm.detailRefreshing.value },
    )
    val chapterListState = rememberSaveable(series?.id ?: "", saver = LazyListState.Saver) { LazyListState() }

    var synopsisExpanded by remember(series?.id) { mutableStateOf(false) }
    var synopsisTruncated by remember(series?.id) { mutableStateOf(false) }
    var showCategoriesSheet by remember { mutableStateOf(false) }
    var showChapterFilterSheet by remember { mutableStateOf(false) }
    var showDownloadSheet by remember { mutableStateOf(false) }
    var showReaderModeSheet by remember { mutableStateOf(false) }
    var selectedChapterIds by remember(series?.id) { mutableStateOf<Set<String>>(emptySet()) }
    val multiSelect = selectedChapterIds.isNotEmpty()

    BackHandler(enabled = multiSelect) {
        selectedChapterIds = emptySet()
    }

    val resumeTarget = remember(detail.allChapters, detail.chapters) {
        val base = detail.allChapters.ifEmpty { detail.chapters }
        val asc = sortMangaChaptersAscending(base)
        asc.firstOrNull { !it.isRead } ?: asc.lastOrNull()
    }

    PredictiveBackContainer(enabled = !multiSelect, onBack = onBack) {
    Surface(Modifier.fillMaxSize(), color = Ink.Background) {
        Scaffold(
            containerColor = Ink.Background,
            floatingActionButton = {
                if (!multiSelect && series != null && resumeTarget != null) {
                    val hasProgress = detail.chapters.any { it.isRead || it.lastPageRead > 0 }
                    val chLabel = formatChapterNumber(resumeTarget.chapterNumber).ifBlank { resumeTarget.name }
                    val label = if (hasProgress) "Resume" else "Start"
                    Surface(
                        onClick = { vm.openChapterInReader(series.id, resumeTarget.id) },
                        shape = RoundedCornerShape(14.dp),
                        color = Ink.Accent,
                        contentColor = Ink.OnAccent,
                        shadowElevation = 4.dp,
                        modifier = Modifier.semantics {
                            contentDescription = if (hasProgress) "Resume $chLabel" else "Start reading"
                        },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(Symbols.Forward, null, Modifier.size(16.dp))
                        }
                    }
                }
            },
            bottomBar = {
                if (multiSelect && series != null) {
                    val chosen = detail.chapters.filter { it.id in selectedChapterIds }
                    Surface(color = Ink.Surface, tonalElevation = 4.dp) {
                        Column {
                            HorizontalDivider(color = Ink.Line, thickness = .5.dp)
                            Row(
                                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton({
                                    vm.markChaptersRead(series.id, chosen.map { it.id }, isRead = true)
                                    selectedChapterIds = emptySet()
                                }) { Text("Read", color = Ink.Accent) }
                                TextButton({
                                    vm.markChaptersRead(series.id, chosen.map { it.id }, isRead = false)
                                    selectedChapterIds = emptySet()
                                }) { Text("Unread", color = Ink.Text) }
                                if (chosen.size == 1) {
                                    TextButton({
                                        vm.markPreviousChaptersRead(series.id, chosen.first())
                                        selectedChapterIds = emptySet()
                                    }) { Text("Prev read", color = Ink.Text) }
                                }
                                IconButton({
                                    val anyUnbookmarked = chosen.any { !it.isBookmarked }
                                    vm.toggleChaptersBookmarked(series.id, chosen.map { it.id }, bookmarked = anyUnbookmarked)
                                    selectedChapterIds = emptySet()
                                }) { Icon(Symbols.Bookmark, "Bookmark selected", Modifier.size(19.dp), tint = Ink.Warm) }
                                IconButton({
                                    vm.downloadChapters(chosen.filter { !it.isDownloaded }.map { it.id })
                                    selectedChapterIds = emptySet()
                                }) { Icon(Symbols.Download, "Download selected", Modifier.size(19.dp), tint = Ink.Accent) }
                                if (chosen.any { it.isDownloaded }) {
                                    IconButton({
                                        vm.deleteChaptersDownloads(chosen.filter { it.isDownloaded }.map { it.id })
                                        selectedChapterIds = emptySet()
                                    }) { Icon(Symbols.Delete, "Delete downloads", Modifier.size(19.dp), tint = Ink.Error) }
                                }
                            }
                        }
                    }
                }
            },
        ) { insets ->
            PullToRefreshBox(
                isRefreshing = detailRefreshing,
                onRefresh = { vm.refreshActiveSeriesDetail(refreshOnline = true) },
                state = pullState,
                modifier = Modifier.fillMaxSize(),
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = detailRefreshing,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding()),
                        containerColor = Ink.Raised,
                        color = Ink.Accent,
                    )
                },
            ) {
                if (series == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Ink.Accent)
                    }
                } else {
                    Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = chapterListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = insets.calculateTopPadding() + 8.dp,
                            bottom = insets.calculateBottomPadding() + 88.dp,
                        ),
                    ) {
                        // Top bar
                        item(key = "topbar", contentType = "topbar") {
                            Row(
                                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton({ if (multiSelect) selectedChapterIds = emptySet() else onBack() }) {
                                    Icon(if (multiSelect) Symbols.Close else Symbols.Back, "Back", tint = Ink.Text)
                                }
                                if (multiSelect) {
                                    Text("${selectedChapterIds.size} selected", style = MaterialTheme.typography.titleMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                                    TextButton({
                                        selectedChapterIds = if (selectedChapterIds.size == detail.chapters.size) emptySet()
                                        else detail.chapters.map { it.id }.toSet()
                                    }) { Text(if (selectedChapterIds.size == detail.chapters.size) "None" else "All") }
                                } else {
                                    Spacer(Modifier.weight(1f))
                                    IconButton({ showDownloadSheet = true }) {
                                        Icon(Symbols.Download, "Download chapters", tint = Ink.Text, modifier = Modifier.size(21.dp))
                                    }
                                    if (series.inLibrary) {
                                        IconButton({ vm.startMigration(series.id) }) {
                                            Icon(Symbols.Migrate, "Migrate series", tint = Ink.Text, modifier = Modifier.size(21.dp))
                                        }
                                    }
                                    IconButton({ vm.refreshActiveSeriesDetail(refreshOnline = true) }, enabled = !detail.loading) {
                                        Icon(Symbols.Refresh, "Refresh series", tint = Ink.Muted, modifier = Modifier.size(21.dp))
                                    }
                                }
                            }
                        }

                        // Hero header
                        item(key = "hero", contentType = "hero") {
                            Row(
                                Modifier.fillMaxWidth().padding(bottom = 14.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                MangaCover(series.id, series.title, series.coverPath, context, Modifier.width(104.dp).height(152.dp))
                                Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(series.title, style = MaterialTheme.typography.headlineMedium, color = Ink.Text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    val creator = listOf(series.author, series.artist).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                                    if (creator.isNotBlank()) {
                                        Text(creator, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Surface(color = Ink.Raised, shape = RoundedCornerShape(6.dp)) {
                                            Text(series.statusLabel, color = Ink.Accent, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
                                        }
                                        if (series.sourceName.isNotBlank()) {
                                            Text(series.sourceName, color = Ink.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }

                        // Library / Shelves pills
                        item(key = "actions", contentType = "actions") {
                            Row(
                                Modifier.fillMaxWidth().padding(bottom = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    onClick = {
                                        if (!series.inLibrary && allCategories.size > 1) {
                                            showCategoriesSheet = true
                                        } else {
                                            val defaultIds = allCategories.filter { it.isDefault }.map { it.id }.toSet()
                                            vm.toggleSeriesInLibrary(series.id, series.inLibrary, defaultIds)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (series.inLibrary) Ink.Accent.copy(alpha = .14f) else Ink.Surface,
                                    border = BorderStroke(
                                        .5.dp,
                                        if (series.inLibrary) Ink.Accent.copy(alpha = .45f) else Ink.Line.copy(alpha = .7f),
                                    ),
                                    modifier = Modifier.height(38.dp),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 13.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            if (series.inLibrary) Symbols.Check else Symbols.Add,
                                            null,
                                            Modifier.size(15.dp),
                                            tint = if (series.inLibrary) Ink.Accent else Ink.Muted,
                                        )
                                        Text(
                                            if (series.inLibrary) "In library" else "Add to library",
                                            color = if (series.inLibrary) Ink.Accent else Ink.Text,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (allCategories.isNotEmpty()) {
                                    val shelfNames = allCategories.filter { it.id in detail.categoryIds }.map { it.name }
                                    Surface(
                                        onClick = { showCategoriesSheet = true },
                                        shape = RoundedCornerShape(10.dp),
                                        color = Ink.Surface,
                                        border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .7f)),
                                        modifier = Modifier.height(38.dp).weight(1f, fill = false),
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 13.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                Symbols.Shelf,
                                                null,
                                                Modifier.size(15.dp),
                                                tint = if (shelfNames.isNotEmpty()) Ink.Accent else Ink.Muted,
                                            )
                                            Text(
                                                if (shelfNames.isEmpty()) "Shelves" else shelfNames.joinToString(", "),
                                                color = Ink.Text,
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                val currentModeLabel = series.preferredReaderMode
                                    ?.let { runCatching { MangaReaderMode.valueOf(it) }.getOrNull()?.label }
                                    ?: "Auto"
                                Surface(
                                    onClick = { showReaderModeSheet = true },
                                    shape = RoundedCornerShape(10.dp),
                                    color = Ink.Surface,
                                    border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .7f)),
                                    modifier = Modifier.height(38.dp),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(Symbols.Book, null, Modifier.size(14.dp), tint = Ink.Muted)
                                        Text(currentModeLabel, color = Ink.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    }
                                }
                            }
                        }

                        // Expandable Synopsis & Genres
                        if (series.description.isNotBlank() || series.genres.isNotEmpty()) {
                            item(key = "synopsis", contentType = "synopsis") {
                                Column(
                                    Modifier.padding(bottom = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (series.description.isNotBlank()) {
                                        Column(Modifier.clickable { synopsisExpanded = !synopsisExpanded }) {
                                            Text(
                                                series.description,
                                                color = Ink.Muted,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = if (synopsisExpanded) 40 else 3,
                                                overflow = TextOverflow.Ellipsis,
                                                onTextLayout = { result ->
                                                    if (!synopsisExpanded) synopsisTruncated = result.hasVisualOverflow
                                                },
                                            )
                                            if (synopsisTruncated || synopsisExpanded) {
                                                Text(
                                                    if (synopsisExpanded) "Show less" else "Show more",
                                                    color = Ink.Accent,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(top = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (series.genres.isNotEmpty()) {
                                        CompactChipFlowRow(horizontalSpacing = 6.dp, verticalSpacing = 6.dp) {
                                            series.genres.forEach { genre ->
                                                Surface(
                                                    onClick = {
                                                        vm.search(genre)
                                                        vm.destination(MangaDestination.LIBRARY)
                                                        onBack()
                                                    },
                                                    color = Ink.Surface,
                                                    shape = RoundedCornerShape(8.dp),
                                                    border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .5f)),
                                                ) {
                                                    Text(genre, color = Ink.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (detail.error != null) {
                            item(key = "err", contentType = "err") {
                                Text(
                                    detail.error.orEmpty(),
                                    color = Ink.Error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(bottom = 10.dp),
                                )
                            }
                        }

                        // Chapter list header & controls
                        item(key = "ch-header", contentType = "ch-header") {
                            Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${detail.chapters.size} chapters",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Ink.Text,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(vm::toggleDetailReverseSort) {
                                    Icon(Symbols.Sort, "Reverse chapter sort", Modifier.size(20.dp), tint = if (detail.reverseSort) Ink.Accent else Ink.Muted)
                                }
                                IconButton({ showChapterFilterSheet = true }) {
                                    Icon(
                                        Symbols.Filter,
                                        "Filter chapters",
                                        Modifier.size(20.dp),
                                        tint = if (detail.chapterFilter != ChapterFilterMode.ALL) Ink.Accent else Ink.Muted,
                                    )
                                }
                            }
                        }

                        // Fused virtualized chapter list
                        itemsIndexed(detail.chapters, key = { _, ch -> ch.id }, contentType = { _, _ -> "chapter" }) { idx, chapter ->
                            val isSelected = chapter.id in selectedChapterIds
                            val isFirst = idx == 0
                            val isLast = idx == detail.chapters.lastIndex
                            val rowShape: Shape = when {
                                isFirst && isLast -> RoundedCornerShape(14.dp)
                                isFirst -> RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
                                isLast -> RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)
                                else -> RectangleShape
                            }
                            ChapterRowItem(
                                chapter = chapter,
                                selected = isSelected,
                                multiSelect = multiSelect,
                                hapticSwipeEnabled = prefs.hapticChapterSwipe,
                                shape = rowShape,
                                showDivider = !isLast,
                                progress = downloadProgress[chapter.id],
                                onClick = {
                                    if (multiSelect) {
                                        selectedChapterIds = if (isSelected) selectedChapterIds - chapter.id else selectedChapterIds + chapter.id
                                    } else {
                                        vm.openChapterInReader(series.id, chapter.id)
                                    }
                                },
                                onLongClick = {
                                    selectedChapterIds = if (isSelected) selectedChapterIds - chapter.id else selectedChapterIds + chapter.id
                                },
                                onMarkRead = { vm.markChaptersRead(series.id, listOf(chapter.id), !chapter.isRead) },
                                onMarkPreviousRead = { vm.markPreviousChaptersRead(series.id, chapter) },
                                onBookmark = { vm.toggleChaptersBookmarked(series.id, listOf(chapter.id), !chapter.isBookmarked) },
                                onDownload = { vm.downloadChapter(chapter.id) },
                                onDownloadServer = { vm.downloadChaptersToServer(series.id, listOf(chapter.id)) },
                                onCancelDownload = { vm.cancelChapterDownload(chapter.id) },
                                onDeleteDownload = { vm.deleteChapterDownload(chapter.id) },
                                onDeleteServerDownload = { vm.deleteChaptersFromServer(series.id, listOf(chapter.id)) },
                            )
                        }
                    }
                    val dynamicHeaderCount = 4 +
                        (if (series.description.isNotBlank() || series.genres.isNotEmpty()) 1 else 0) +
                        (if (detail.error != null) 1 else 0)
                    LazyListFastScrollbar(
                        state = chapterListState,
                        itemCount = detail.chapters.size,
                        headerCount = dynamicHeaderCount,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = insets.calculateTopPadding() + 48.dp, bottom = insets.calculateBottomPadding() + 88.dp),
                        labelForItem = { idx ->
                            val ch = detail.chapters.getOrNull(idx) ?: return@LazyListFastScrollbar ""
                            formatChapterNumber(ch.chapterNumber).ifBlank { ch.name }
                        },
                    )
                    }
                }
            }
        }
    }
    }

    if (showDownloadSheet && series != null) {
        MangaDownloadSheet(
            series = series,
            chapters = detail.allChapters.ifEmpty { detail.chapters },
            onDownloadLocal = { ids -> vm.downloadChapters(ids) },
            onDownloadServer = { ids -> vm.downloadChaptersToServer(series.id, ids) },
            onDeleteLocal = { vm.deleteSeriesDownloads(series.id) },
            onDeleteServer = { ids -> vm.deleteChaptersFromServer(series.id, ids) },
            dismiss = { showDownloadSheet = false },
        )
    }

    if (showCategoriesSheet && series != null) {
        MangaCategoryPickerSheet(
            categories = allCategories,
            initialSelected = detail.categoryIds,
            onSave = { selected ->
                showCategoriesSheet = false
                vm.updateSeriesCategories(series.id, selected)
            },
            dismiss = { showCategoriesSheet = false },
        )
    }

    if (showReaderModeSheet && series != null) {
        val currentMode = series.preferredReaderMode
            ?.let { runCatching { MangaReaderMode.valueOf(it) }.getOrNull() }
            ?: prefs.mangaReaderMode
        ReaderSheet(dismiss = { showReaderModeSheet = false }) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
                Text("Series reading mode", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(6.dp))
                Text("Saved for ${series.title}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                MangaReaderModePicker(currentMode) { chosen ->
                    vm.setSeriesReaderMode(series.id, chosen)
                    showReaderModeSheet = false
                }
            }
        }
    }

    if (showChapterFilterSheet) {
        ReaderSheet(dismiss = { showChapterFilterSheet = false }) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                Text("Filter chapters", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(14.dp))
                ChapterFilterMode.entries.forEach { mode ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.setDetailChapterFilter(mode)
                                showChapterFilterSheet = false
                            }
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(mode.label, Modifier.weight(1f), color = if (detail.chapterFilter == mode) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium)
                        if (detail.chapterFilter == mode) Icon(Symbols.Check, "Selected", Modifier.size(18.dp), tint = Ink.Accent)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ChapterRowItem(
    chapter: MangaChapterEntity,
    selected: Boolean,
    multiSelect: Boolean,
    hapticSwipeEnabled: Boolean,
    shape: Shape,
    showDivider: Boolean,
    progress: MangaDownloadProgress?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMarkRead: () -> Unit,
    onMarkPreviousRead: () -> Unit,
    onBookmark: () -> Unit,
    onDownload: () -> Unit,
    onDownloadServer: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onDeleteServerDownload: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()) }
    val dateLabel = remember(chapter.uploadDate) {
        if (chapter.uploadDate > 0L) {
            Instant.ofEpochMilli(chapter.uploadDate).atZone(ZoneId.systemDefault()).toLocalDate().format(dateFormatter)
        } else ""
    }
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val maxSwipePx = remember(density) { with(density) { 116.dp.toPx() } }
    val triggerSwipePx = remember(density) { with(density) { 64.dp.toPx() } }
    val offsetX = remember(chapter.id) { Animatable(0f) }
    var crossedThreshold by remember(chapter.id) { mutableStateOf(false) }
    val currentHapticEnabled by rememberUpdatedState(hapticSwipeEnabled)
    val currentOnMarkRead by rememberUpdatedState(onMarkRead)
    val dragState = rememberDraggableState { delta ->
        if (!multiSelect) {
            val next = (offsetX.value + delta).coerceIn(0f, maxSwipePx)
            if (next >= triggerSwipePx && !crossedThreshold) {
                crossedThreshold = true
                if (currentHapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            } else if (next < triggerSwipePx * 0.85f && crossedThreshold) {
                crossedThreshold = false
            }
            scope.launch {
                offsetX.snapTo(next)
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Surface),
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (offsetX.value > 1f) {
                val armed = offsetX.value >= triggerSwipePx
                Box(
                    Modifier
                        .matchParentSize()
                        .background(
                            when {
                                !armed -> Ink.Raised
                                chapter.isRead -> Ink.Raised
                                else -> Ink.Accent.copy(alpha = .22f)
                            },
                        )
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            if (chapter.isRead) Symbols.Unread else Symbols.Check,
                            null,
                            Modifier.size(16.dp),
                            tint = if (armed && !chapter.isRead) Ink.Accent else Ink.Muted,
                        )
                        Text(
                            if (chapter.isRead) "Unread" else "Read",
                            color = if (armed && !chapter.isRead) Ink.Accent else Ink.Muted,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .background(if (selected) Ink.Accent.copy(alpha = .16f) else Ink.Surface)
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Horizontal,
                        enabled = !multiSelect,
                        onDragStopped = {
                            val shouldTrigger = offsetX.value >= triggerSwipePx
                            crossedThreshold = false
                            scope.launch {
                                offsetX.animateTo(0f, animationSpec = spring(dampingRatio = 0.8f, stiffness = 450f))
                            }
                            if (shouldTrigger) currentOnMarkRead()
                        },
                    )
                    .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select chapter")
                    .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(2.5.dp)
                        .height(20.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (!chapter.isRead) Ink.Accent.copy(alpha = .85f) else Color.Transparent),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (chapter.isBookmarked) {
                            Icon(Symbols.Bookmark, "Bookmarked", Modifier.size(13.dp), tint = Ink.Warm)
                        }
                        Text(
                            chapter.name,
                            color = if (chapter.isRead) Ink.Muted.copy(alpha = .78f) else Ink.Text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (chapter.isRead) FontWeight.Normal else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val meta = buildList {
                        if (dateLabel.isNotBlank()) add(dateLabel)
                        if (chapter.scanlator.isNotBlank()) add(chapter.scanlator)
                        if (!chapter.isRead && chapter.lastPageRead > 0) add("Page ${chapter.lastPageRead + 1}")
                        if (chapter.isDownloaded && chapter.localBytes > 0L) add(formatBytes(chapter.localBytes))
                        if (chapter.serverDownloaded) add("On server")
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            meta,
                            color = if (chapter.isRead) Ink.Muted.copy(alpha = .62f) else Ink.Muted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ChapterDownloadButton(
                    chapter = chapter,
                    progress = progress,
                    onDownload = onDownload,
                    onCancel = onCancelDownload,
                    onDelete = onDeleteDownload,
                )
                Box {
                    IconButton({ menuOpen = true }, modifier = Modifier.size(44.dp)) {
                        Icon(Symbols.More, "Chapter actions", Modifier.size(17.dp), tint = Ink.Muted)
                    }
                    DropdownMenu(menuOpen, { menuOpen = false }, containerColor = Ink.Raised) {
                        DropdownMenuItem(
                            text = { Text(if (chapter.isRead) "Mark as unread" else "Mark as read") },
                            onClick = { menuOpen = false; onMarkRead() },
                        )
                        DropdownMenuItem(
                            text = { Text("Mark all previous as read") },
                            onClick = { menuOpen = false; onMarkPreviousRead() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (chapter.isBookmarked) "Remove bookmark" else "Bookmark") },
                            onClick = { menuOpen = false; onBookmark() },
                        )
                        if (chapter.isDownloaded) {
                            DropdownMenuItem(
                                text = { Text("Delete local download", color = Ink.Error) },
                                onClick = { menuOpen = false; onDeleteDownload() },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Download to device") },
                                onClick = { menuOpen = false; onDownload() },
                            )
                        }
                        if (chapter.serverDownloaded) {
                            DropdownMenuItem(
                                text = { Text("Delete server download", color = Ink.Error) },
                                onClick = { menuOpen = false; onDeleteServerDownload() },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Download on server") },
                                onClick = { menuOpen = false; onDownloadServer() },
                            )
                        }
                    }
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 24.dp, end = 14.dp),
                thickness = .5.dp,
                color = Ink.Line.copy(alpha = .45f),
            )
        }
    }
}

@Composable
fun MangaCategoryPickerSheet(
    categories: List<MangaCategoryEntity>,
    initialSelected: Set<Int>,
    onSave: (Set<Int>) -> Unit,
    dismiss: () -> Unit,
) {
    val assignable = remember(categories) {
        categories.filterNot { it.isDefault && it.id == 0 }.ifEmpty { categories }
    }
    var selected by remember(initialSelected) { mutableStateOf(initialSelected) }
    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Assign shelves", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text("Synced with your Suwayomi categories", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(14.dp))
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(assignable, key = { it.id }) { cat ->
                    val checked = cat.id in selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(checked, role = Role.Checkbox) { next ->
                                selected = if (next) selected + cat.id else selected - cat.id
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(cat.name, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onSave(selected) },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Save shelves") }
        }
    }
}

@Composable
fun MangaDisplayFilterSheet(
    vm: MangaViewModel,
    ui: MangaLibraryUi,
    dismiss: () -> Unit,
) {
    ReaderSheet(dismiss) {
        Text("Display, sort & filter", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text("Layout", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 10.dp))
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "List", 2 to "2 col", 3 to "3 col", 4 to "4 col").forEach { (cols, label) ->
                        FilterChip(
                            selected = ui.gridColumns == cols,
                            onClick = { vm.setGridColumns(cols) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Text("Sort by", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            MangaSort.entries.forEach { sort ->
                val active = ui.filter.sort == sort
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (active) vm.setSort(sort, !ui.filter.ascending)
                            else vm.setSort(sort, sort == MangaSort.ALPHABETICAL)
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(sort.label, Modifier.weight(1f), color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium)
                    if (active) {
                        Text(if (ui.filter.ascending) "Asc" else "Desc", color = Ink.Accent, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(end = 6.dp))
                        Icon(if (ui.filter.ascending) Symbols.Up else Symbols.Down, null, Modifier.size(16.dp), tint = Ink.Accent)
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(ui.filter.pushCaughtUpToBottom, role = Role.Switch, onValueChange = vm::setPushCaughtUpToBottom)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("Push caught-up series to bottom", style = MaterialTheme.typography.bodyMedium)
                    Text("Keep series with unread chapters at the top", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(ui.filter.pushCaughtUpToBottom, onCheckedChange = null)
            }

            Text("Filter", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
            CompactChipFlowRow(horizontalSpacing = 8.dp, verticalSpacing = 8.dp) {
                FilterChip(selected = ui.filter.unreadOnly, onClick = { vm.setUnreadOnly(!ui.filter.unreadOnly) }, label = { Text("Unread only") })
                FilterChip(selected = ui.filter.downloadedOnly, onClick = { vm.setDownloadedOnly(!ui.filter.downloadedOnly) }, label = { Text("Downloaded only") })
                FilterChip(selected = ui.filter.bookmarkedOnly, onClick = { vm.setBookmarkedOnly(!ui.filter.bookmarkedOnly) }, label = { Text("Bookmarked") })
                MangaStatusFilter.entries.filter { it != MangaStatusFilter.ALL }.forEach { status ->
                    FilterChip(
                        selected = ui.filter.status == status,
                        onClick = { vm.setStatusFilter(if (ui.filter.status == status) MangaStatusFilter.ALL else status) },
                        label = { Text(status.label) },
                    )
                }
            }

            if (ui.availableSources.isNotEmpty()) {
                Text("By source", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
                CompactChipFlowRow(horizontalSpacing = 8.dp, verticalSpacing = 8.dp) {
                    ui.availableSources.forEach { src ->
                        FilterChip(
                            selected = ui.filter.sourceName == src,
                            onClick = { vm.setSourceFilter(if (ui.filter.sourceName == src) "" else src) },
                            label = { Text(src) },
                        )
                    }
                }
            }

            if (ui.filter.hasActiveFilters) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Ink.Line)
                TextButton(vm::clearFilters) { Text("Reset all filters", color = Ink.Error) }
            }
        }
    }
}

@Composable
fun ManageShelvesSheet(
    vm: MangaViewModel,
    ui: MangaLibraryUi,
    dismiss: () -> Unit,
) {
    val creating by vm.creatingCategory.collectAsStateWithLifecycle()
    val createError by vm.createCategoryError.collectAsStateWithLifecycle()
    var showCreateDialog by remember { mutableStateOf(false) }

    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Shelves", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(ui.showAllShelf, role = Role.Switch, onValueChange = vm::setShowAllShelf)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Show \"All\" shelf", style = MaterialTheme.typography.bodyMedium)
                    Text("Display a combined shelf across all categories", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(ui.showAllShelf, onCheckedChange = null)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line)
            ActionRow("New shelf", Symbols.Add, "Create a new category on Suwayomi") {
                vm.clearCreateCategoryError()
                showCreateDialog = true
            }
            if (ui.allCategories.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line)
                Text("Visible Suwayomi categories", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(ui.allCategories, key = { it.id }) { cat ->
                        val visible = !cat.hidden
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .toggleable(visible, role = Role.Checkbox) { next -> vm.setCategoryHidden(cat.id, hidden = !next) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = visible, onCheckedChange = null)
                            Spacer(Modifier.width(12.dp))
                            Text(cat.name, Modifier.weight(1f), color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                            Text("${ui.countByCategory[cat.id] ?: 0}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var shelfName by remember { mutableStateOf("") }
        val submit = {
            if (!creating) {
                vm.createCategory(shelfName) {
                    showCreateDialog = false
                }
            }
        }
        AlertDialog(
            onDismissRequest = {
                if (!creating) {
                    vm.clearCreateCategoryError()
                    showCreateDialog = false
                }
            },
            title = { Text("New shelf") },
            text = {
                Column {
                    OutlinedTextField(
                        value = shelfName,
                        onValueChange = {
                            shelfName = it.take(80)
                            if (createError != null) vm.clearCreateCategoryError()
                        },
                        label = { Text("Shelf name") },
                        singleLine = true,
                        enabled = !creating,
                        isError = createError != null,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                    if (createError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(createError.orEmpty(), color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = submit,
                    enabled = !creating && shelfName.isNotBlank(),
                ) {
                    if (creating) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                    } else {
                        Text("Create")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        vm.clearCreateCategoryError()
                        showCreateDialog = false
                    },
                    enabled = !creating,
                ) { Text("Cancel") }
            },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
fun MangaSettingsSheet(
    vm: MangaViewModel,
    ui: MangaLibraryUi,
    history: ReadingHistorySummary,
    onOpenStats: () -> Unit,
    onManageShelves: () -> Unit,
    dismiss: () -> Unit,
) {
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val servers by vm.servers.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val downloadedChapters = remember(downloads) { downloads.map { it.chapter }.filter { it.isDownloaded } }
    val serverDownloadedCount by vm.serverDownloadedCount.collectAsStateWithLifecycle()
    val serverDownloadStatus by vm.serverDownloadStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showRemoveDownloads by remember { mutableStateOf(false) }
    var showServerQueue by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            vm.setNotifyNewChapters(true)
        } else {
            vm.message.value = "Notification permission denied"
        }
    }

    val toggleNotifications: (Boolean) -> Unit = { wantEnabled ->
        if (!wantEnabled) {
            vm.setNotifyNewChapters(false)
        } else if (Build.VERSION.SDK_INT >= 33 && !MangaUpdateNotifier.canPostNotifications(context)) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.setNotifyNewChapters(true)
        }
    }

    ReaderSheet(dismiss) {
        Text("Manga settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            SectionLabel("Reading", topPadding = 16.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(prefs.mangaIncognito, role = Role.Switch, onValueChange = vm::setIncognito)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Incognito, null, Modifier.size(20.dp), tint = if (prefs.mangaIncognito) Ink.Warm else Ink.Muted)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("Incognito mode", style = MaterialTheme.typography.bodyMedium)
                    Text("Pauses reading history and Suwayomi progress sync", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(prefs.mangaIncognito, onCheckedChange = null)
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(prefs.mangaNotifyNewChapters, role = Role.Switch, onValueChange = toggleNotifications)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Bell, null, Modifier.size(20.dp), tint = if (prefs.mangaNotifyNewChapters) Ink.Accent else Ink.Muted)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("New chapter notifications", style = MaterialTheme.typography.bodyMedium)
                    Text("Notify when library updates find new releases", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(prefs.mangaNotifyNewChapters, onCheckedChange = null)
            }

            Spacer(Modifier.height(10.dp))
            Text("Fallback reader mode", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Text("Manhwa/Manhua shelves default to Webtoon; Manga defaults to Paged (RTL).", color = Ink.Muted.copy(alpha = .75f), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(10.dp))
            MangaReaderModePicker(prefs.mangaReaderMode, vm::setDefaultReaderMode)

            Spacer(Modifier.height(16.dp))
            Surface(
                color = Ink.Raised.copy(alpha = .55f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().clickable { dismiss(); onOpenStats() },
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Symbols.History, null, Modifier.size(18.dp), tint = Ink.Accent)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Reading statistics & history", style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                        val hint = if (history.totalDurationMs > 0L) {
                            "${formatReadingDuration(history.totalDurationMs)} total · ${history.streakDays}d streak"
                        } else "Books & manga sessions unified"
                        Text(hint, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(Symbols.Forward, null, Modifier.size(16.dp), tint = Ink.Accent)
                }
            }

            SectionLabel("Suwayomi-Server")
            if (servers.size > 1) {
                servers.forEach { server ->
                    val active = server.id == connection?.id
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.selectServer(server.id); dismiss() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(server.displayName, color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(server.endpoint, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (active) Icon(Symbols.Check, "Active server", Modifier.size(18.dp), tint = Ink.Accent)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Ink.Line)
            } else if (connection != null) {
                Text(connection!!.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                val routeHint = if (connection!!.allRoutes.size > 1) "${connection!!.endpoint} · ${connection!!.allRoutes.size} routes" else connection!!.endpoint
                Text("$routeHint · ${connection!!.authMode.label}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }

            ActionRow("Edit Suwayomi server", Symbols.Server) { dismiss(); vm.editConnection(true) }
            ActionRow("Add Suwayomi server", Symbols.Add) { dismiss(); vm.addServer(true) }
            ActionRow("Manage shelves", Symbols.Shelf) { dismiss(); onManageShelves() }
            val localBytes = remember(downloadedChapters) { downloadedChapters.sumOf { it.localBytes } }
            val removeDownloadsSub = when {
                downloadedChapters.isNotEmpty() && serverDownloadedCount > 0 ->
                    "${downloadedChapters.size} on device (${formatBytes(localBytes)}) · $serverDownloadedCount on server"
                downloadedChapters.isNotEmpty() ->
                    "${downloadedChapters.size} chapter${if (downloadedChapters.size == 1) "" else "s"} · ${formatBytes(localBytes)} on device"
                serverDownloadedCount > 0 ->
                    "$serverDownloadedCount cached on server"
                else -> "Clear device or server downloads"
            }
            ActionRow("Remove all downloads", Symbols.Delete, removeDownloadsSub) {
                showRemoveDownloads = true
            }
            val serverQueueSub = if (serverDownloadStatus.queue.isNotEmpty()) {
                "${serverDownloadStatus.queue.size} queued · ${if (serverDownloadStatus.isRunning) "Running" else "Paused"}"
            } else {
                "Inspect, pause, resume, or clear server downloads"
            }
            ActionRow("Server download queue", Symbols.Download, serverQueueSub) {
                vm.refreshServerDownloadStatus()
                showServerQueue = true
            }
            val selectedShelfName = ui.visibleCategories.firstOrNull { it.id == ui.selectedCategoryId }?.name
            val updateScopeSub = if (selectedShelfName != null) {
                "Checks \"$selectedShelfName\" shelf on Suwayomi for new chapters"
            } else {
                "Checks your full Suwayomi library for new chapters"
            }
            ActionRow("Trigger server library update", Symbols.Updates, updateScopeSub) {
                vm.triggerServerLibraryUpdate(ui.selectedCategoryId)
                dismiss()
            }

            GlobalSettingsSection(
                prefs = prefs,
                onSelectTheme = vm::setAppTheme,
                onVolumeKeyNav = vm::setVolumeKeyNavigation,
                onReaderMiniHud = vm::setReaderMiniHud,
                onHapticChapterSwipe = vm::setHapticChapterSwipe,
            )

            AboutSettingsSection()
        }
    }

    if (showRemoveDownloads) {
        RemoveMangaDownloadsSheet(
            localCount = downloadedChapters.size,
            localBytes = downloadedChapters.sumOf { it.localBytes },
            serverCount = serverDownloadedCount,
            hasServer = connection != null,
            onClearLocal = vm::deleteAllLocalDownloads,
            onClearServer = vm::deleteAllServerDownloads,
            dismiss = { showRemoveDownloads = false },
        )
    }

    if (showServerQueue) {
        ServerDownloadQueueSheet(
            status = serverDownloadStatus,
            onRefresh = vm::refreshServerDownloadStatus,
            onStart = vm::startServerDownloader,
            onStop = vm::stopServerDownloader,
            onClear = vm::clearServerDownloader,
            onDequeue = vm::dequeueServerDownload,
            dismiss = { showServerQueue = false },
        )
    }
}

@Composable
fun MangaReaderModePicker(selected: MangaReaderMode, onSelect: (MangaReaderMode) -> Unit) {
    val rows = remember { MangaReaderMode.entries.chunked(2) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(12.dp))
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        rows.forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEach { mode ->
                    val active = mode == selected
                    val icon = when (mode) {
                        MangaReaderMode.WEBTOON -> Symbols.Webtoon
                        MangaReaderMode.PAGED_RTL -> Symbols.Book
                        MangaReaderMode.PAGED_LTR -> Symbols.Book
                        MangaReaderMode.DOUBLE_PAGE -> Symbols.DoublePage
                    }
                    Surface(
                        onClick = { onSelect(mode) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics { this.selected = active },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) Ink.Accent.copy(alpha = .15f) else Ink.Raised,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, Modifier.size(17.dp), tint = if (active) Ink.Accent else Ink.Muted)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Ink.Accent else Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
