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
import androidx.compose.foundation.shape.CircleShape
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
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.formatLocalizedDate
import app.dandelion.reader.i18n.localizedLabel
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.AppUpdateState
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
    var confirmRemoveLocalComic by remember { mutableStateOf(false) }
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
                    val lang = LocalAppLanguage.current
                    val hasProgress = detail.chapters.any { it.isRead || it.lastPageRead > 0 }
                    val chLabel = formatChapterNumber(resumeTarget.chapterNumber, lang).ifBlank { resumeTarget.name }
                    val label = if (hasProgress) t("Resume", "Continuar") else t("Start", "Empezar")
                    Surface(
                        onClick = { vm.openChapterInReader(series.id, resumeTarget.id) },
                        shape = RoundedCornerShape(14.dp),
                        color = Ink.Accent,
                        contentColor = Ink.OnAccent,
                        shadowElevation = 4.dp,
                        modifier = Modifier.semantics {
                            contentDescription = if (hasProgress) tr("Resume $chLabel", "Continuar $chLabel", lang) else tr("Start reading", "Empezar a leer", lang)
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
                                }) { Text(t("Read", "Leído"), color = Ink.Accent) }
                                TextButton({
                                    vm.markChaptersRead(series.id, chosen.map { it.id }, isRead = false)
                                    selectedChapterIds = emptySet()
                                }) { Text(t("Unread", "No leído"), color = Ink.Text) }
                                if (chosen.size == 1) {
                                    TextButton({
                                        vm.markPreviousChaptersRead(series.id, chosen.first())
                                        selectedChapterIds = emptySet()
                                    }) { Text(t("Prev read", "Ant. leídos"), color = Ink.Text) }
                                }
                                IconButton({
                                    val anyUnbookmarked = chosen.any { !it.isBookmarked }
                                    vm.toggleChaptersBookmarked(series.id, chosen.map { it.id }, bookmarked = anyUnbookmarked)
                                    selectedChapterIds = emptySet()
                                }) { Icon(Symbols.Bookmark, t("Bookmark selected", "Marcar seleccionados"), Modifier.size(19.dp), tint = Ink.Warm) }
                                IconButton({
                                    vm.downloadChapters(chosen.filter { !it.isDownloaded }.map { it.id })
                                    selectedChapterIds = emptySet()
                                }) { Icon(Symbols.Download, t("Download selected", "Descargar seleccionados"), Modifier.size(19.dp), tint = Ink.Accent) }
                                if (chosen.any { it.isDownloaded }) {
                                    IconButton({
                                        vm.deleteChaptersDownloads(chosen.filter { it.isDownloaded }.map { it.id })
                                        selectedChapterIds = emptySet()
                                    }) { Icon(Symbols.Delete, t("Delete downloads", "Eliminar descargas"), Modifier.size(19.dp), tint = Ink.Error) }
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
                                    Icon(if (multiSelect) Symbols.Close else Symbols.Back, t("Back", "Atrás"), tint = Ink.Text)
                                }
                                if (multiSelect) {
                                    Text(t("${selectedChapterIds.size} selected", "${selectedChapterIds.size} seleccionados"), style = MaterialTheme.typography.titleMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                                    TextButton({
                                        selectedChapterIds = if (selectedChapterIds.size == detail.chapters.size) emptySet()
                                        else detail.chapters.map { it.id }.toSet()
                                    }) { Text(if (selectedChapterIds.size == detail.chapters.size) t("None", "Ninguno") else t("All", "Todos")) }
                                } else if (series.isLocalComic) {
                                    Spacer(Modifier.weight(1f))
                                    IconButton({ confirmRemoveLocalComic = true }) {
                                        Icon(Symbols.Delete, t("Remove from library", "Quitar de la biblioteca"), tint = Ink.Error, modifier = Modifier.size(21.dp))
                                    }
                                } else {
                                    Spacer(Modifier.weight(1f))
                                    IconButton({ showDownloadSheet = true }) {
                                        Icon(Symbols.Download, t("Download chapters", "Descargar capítulos"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                                    }
                                    if (series.inLibrary) {
                                        IconButton({ vm.startMigration(series.id) }) {
                                            Icon(Symbols.Migrate, t("Migrate series", "Migrar serie"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                                        }
                                    }
                                    IconButton({ vm.refreshActiveSeriesDetail(refreshOnline = true) }, enabled = !detail.loading) {
                                        Icon(Symbols.Refresh, t("Refresh series", "Actualizar serie"), tint = Ink.Muted, modifier = Modifier.size(21.dp))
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
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            series.localizedStatusLabel(),
                                            color = Ink.Accent,
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                        if (series.sourceName.isNotBlank()) {
                                            Text("·", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                                            Text(series.sourceName, color = Ink.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }

                        // Clean editorial icon-over-label action bar (no bordered pills)
                        item(key = "actions", contentType = "actions") {
                            Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                                HorizontalDivider(color = Ink.Line.copy(alpha = .45f), thickness = .5.dp)
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!series.isLocalComic) {
                                        SeriesActionBarButton(
                                            icon = if (series.inLibrary) Symbols.Check else Symbols.Add,
                                            label = if (series.inLibrary) t("In library", "En la biblioteca") else t("Add to library", "Añadir"),
                                            active = series.inLibrary,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                if (!series.inLibrary && allCategories.size > 1) {
                                                    showCategoriesSheet = true
                                                } else {
                                                    val defaultIds = allCategories.filter { it.isDefault }.map { it.id }.toSet()
                                                    vm.toggleSeriesInLibrary(series.id, series.inLibrary, defaultIds)
                                                }
                                            },
                                        )
                                    }
                                    if (allCategories.isNotEmpty()) {
                                        val shelfNames = allCategories.filter { it.id in detail.categoryIds }.map { it.name }
                                        SeriesActionBarButton(
                                            icon = Symbols.Shelf,
                                            label = if (shelfNames.isEmpty()) t("Shelves", "Estanterías") else shelfNames.joinToString(", "),
                                            active = shelfNames.isNotEmpty(),
                                            modifier = Modifier.weight(1f),
                                            onClick = { showCategoriesSheet = true },
                                        )
                                    }
                                    val currentModeLabel = series.preferredReaderMode
                                        ?.let { runCatching { MangaReaderMode.valueOf(it) }.getOrNull()?.localizedLabel() }
                                        ?: t("Auto", "Auto")
                                    SeriesActionBarButton(
                                        icon = Symbols.Book,
                                        label = currentModeLabel,
                                        active = series.preferredReaderMode != null,
                                        modifier = Modifier.weight(1f),
                                        onClick = { showReaderModeSheet = true },
                                    )
                                }
                                HorizontalDivider(color = Ink.Line.copy(alpha = .45f), thickness = .5.dp)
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
                                                    if (synopsisExpanded) t("Show less", "Mostrar menos") else t("Show more", "Mostrar más"),
                                                    color = Ink.Accent,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(top = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (series.genres.isNotEmpty()) {
                                        InlineTappableMetadataRow(
                                            items = series.genres,
                                            onClickItem = { genre ->
                                                vm.search(genre)
                                                vm.destination(MangaDestination.LIBRARY)
                                                onBack()
                                            },
                                        )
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
                                    t("${detail.chapters.size} chapters", "${detail.chapters.size} capítulos"),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Ink.Text,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(vm::toggleDetailReverseSort) {
                                    Icon(Symbols.Sort, t("Reverse chapter sort", "Invertir orden de capítulos"), Modifier.size(20.dp), tint = if (detail.reverseSort) Ink.Accent else Ink.Muted)
                                }
                                IconButton({ showChapterFilterSheet = true }) {
                                    Icon(
                                        Symbols.Filter,
                                        t("Filter chapters", "Filtrar capítulos"),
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
                                localMode = prefs.mangaLocalMode,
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
            localMode = prefs.mangaLocalMode,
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
            localMode = prefs.mangaLocalMode,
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
                Text(t("Series reading mode", "Modo de lectura de la serie"), style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(6.dp))
                Text(t("Saved for ${series.title}", "Guardado para ${series.title}"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Text(t("Filter chapters", "Filtrar capítulos"), style = MaterialTheme.typography.headlineMedium)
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
                        Text(mode.localizedLabel(), Modifier.weight(1f), color = if (detail.chapterFilter == mode) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium)
                        if (detail.chapterFilter == mode) Icon(Symbols.Check, t("Selected", "Seleccionado"), Modifier.size(18.dp), tint = Ink.Accent)
                    }
                }
            }
        }
    }

    if (confirmRemoveLocalComic && series != null) {
        AlertDialog(
            onDismissRequest = { confirmRemoveLocalComic = false },
            title = { Text(t("Remove local comic?", "¿Quitar cómic local?")) },
            text = {
                Text(
                    t(
                        "Removes \"${series.title}\" from your library. If it lives in a watched comic folder, your original file is kept and will reappear on rescan unless moved or removed.",
                        "Elimina \"${series.title}\" de tu biblioteca. Si está en una carpeta local vigilada, el archivo original se conserva y volverá a aparecer al reescanear salvo que lo muevas o elimines.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    confirmRemoveLocalComic = false
                    vm.removeLocalComicSeries(series.id)
                    onBack()
                }) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = {
                TextButton({ confirmRemoveLocalComic = false }) { Text(t("Cancel", "Cancelar")) }
            },
            containerColor = Ink.Surface,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ChapterRowItem(
    chapter: MangaChapterEntity,
    localMode: Boolean = false,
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
    val lang = LocalAppLanguage.current
    val dateLabel = remember(chapter.uploadDate, lang) {
        if (chapter.uploadDate > 0L) formatLocalizedDate(chapter.uploadDate, includeYear = true, lang = lang) else ""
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
                            if (chapter.isRead) t("Unread", "No leído") else t("Read", "Leído"),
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
                    .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = t("Select chapter", "Seleccionar capítulo"))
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
                            Icon(Symbols.Bookmark, t("Bookmarked", "Marcado"), Modifier.size(13.dp), tint = Ink.Warm)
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
                        if (!chapter.isRead && chapter.lastPageRead > 0) add(tr("Page ${chapter.lastPageRead + 1}", "Página ${chapter.lastPageRead + 1}", lang))
                        if (chapter.isDownloaded && chapter.localBytes > 0L) add(formatBytes(chapter.localBytes))
                        if (!localMode && chapter.serverDownloaded) add(tr("On server", "En el servidor", lang))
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
                if (!chapter.isLocalComicFile) {
                    ChapterDownloadButton(
                        chapter = chapter,
                        progress = progress,
                        onDownload = onDownload,
                        onCancel = onCancelDownload,
                        onDelete = onDeleteDownload,
                    )
                }
                Box {
                    IconButton({ menuOpen = true }, modifier = Modifier.size(44.dp)) {
                        Icon(Symbols.More, t("Chapter actions", "Acciones del capítulo"), Modifier.size(17.dp), tint = Ink.Muted)
                    }
                    DropdownMenu(menuOpen, { menuOpen = false }, containerColor = Ink.Raised) {
                        DropdownMenuItem(
                            text = { Text(if (chapter.isRead) t("Mark as unread", "Marcar como no leído") else t("Mark as read", "Marcar como leído")) },
                            onClick = { menuOpen = false; onMarkRead() },
                        )
                        DropdownMenuItem(
                            text = { Text(t("Mark all previous as read", "Marcar todos los anteriores como leídos")) },
                            onClick = { menuOpen = false; onMarkPreviousRead() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (chapter.isBookmarked) t("Remove bookmark", "Quitar marcador") else t("Bookmark", "Añadir marcador")) },
                            onClick = { menuOpen = false; onBookmark() },
                        )
                        if (!chapter.isLocalComicFile) {
                            if (chapter.isDownloaded) {
                                DropdownMenuItem(
                                    text = { Text(t("Delete local download", "Eliminar descarga local"), color = Ink.Error) },
                                    onClick = { menuOpen = false; onDeleteDownload() },
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text(t("Download to device", "Descargar en el dispositivo")) },
                                    onClick = { menuOpen = false; onDownload() },
                                )
                            }
                            if (!localMode) {
                                if (chapter.serverDownloaded) {
                                    DropdownMenuItem(
                                        text = { Text(t("Delete server download", "Eliminar descarga del servidor"), color = Ink.Error) },
                                        onClick = { menuOpen = false; onDeleteServerDownload() },
                                    )
                                } else {
                                    DropdownMenuItem(
                                        text = { Text(t("Download on server", "Descargar en el servidor")) },
                                        onClick = { menuOpen = false; onDownloadServer() },
                                    )
                                }
                            }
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
    localMode: Boolean = false,
    onSave: (Set<Int>) -> Unit,
    dismiss: () -> Unit,
) {
    val assignable = remember(categories) {
        categories.filterNot { it.isDefault && it.id == 0 }.ifEmpty { categories }
    }
    var selected by remember(initialSelected) { mutableStateOf(initialSelected) }
    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(t("Assign shelves", "Asignar estanterías"), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                if (localMode) t("Stored locally on this device", "Guardado en local en este dispositivo")
                else t("Synced with your Suwayomi categories", "Sincronizado con tus categorías de Suwayomi"),
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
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
            ) { Text(t("Save shelves", "Guardar estanterías")) }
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
        Text(t("Display, sort & filter", "Vista, orden y filtros"), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text(t("Layout", "Diseño"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 10.dp))
            SegmentedRowPicker(
                options = listOf(0, 2, 3, 4),
                selected = ui.gridColumns,
                labelOf = { cols -> if (cols == 0) t("List", "Lista") else "$cols col" },
                onSelect = vm::setGridColumns,
            )

            Text(t("Sort by", "Ordenar por"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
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
                    Text(sort.localizedLabel(), Modifier.weight(1f), color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium)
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
                    Text(t("Push caught-up series to bottom", "Mover series al día al final"), style = MaterialTheme.typography.bodyMedium)
                    Text(t("Keep series with unread chapters at the top", "Mantiene arriba las series con capítulos sin leer"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(ui.filter.pushCaughtUpToBottom, onCheckedChange = null)
            }

            Text(t("Status", "Estado"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
            SegmentedRowPicker(
                options = MangaStatusFilter.entries,
                selected = ui.filter.status,
                labelOf = { it.localizedLabel() },
                onSelect = vm::setStatusFilter,
            )
            Spacer(Modifier.height(6.dp))
            ReaderSettingsSwitchRow(
                title = t("Unread only", "Solo sin leer"),
                subtitle = t("Show series with unread chapters", "Muestra series con capítulos sin leer"),
                checked = ui.filter.unreadOnly,
                onCheckedChange = vm::setUnreadOnly,
            )
            ReaderSettingsSwitchRow(
                title = t("Downloaded only", "Solo descargados"),
                subtitle = t("Show series with offline chapters on this device", "Muestra series con capítulos descargados en este dispositivo"),
                checked = ui.filter.downloadedOnly,
                onCheckedChange = vm::setDownloadedOnly,
            )
            ReaderSettingsSwitchRow(
                title = t("Bookmarked only", "Solo marcados"),
                subtitle = t("Show series containing bookmarked chapters", "Muestra series con capítulos marcados"),
                checked = ui.filter.bookmarkedOnly,
                onCheckedChange = vm::setBookmarkedOnly,
            )

            if (ui.availableSources.isNotEmpty()) {
                Text(t("By source", "Por fuente"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
                ui.availableSources.forEachIndexed { idx, src ->
                    val active = ui.filter.sourceName == src
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { vm.setSourceFilter(if (active) "" else src) }
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(src, Modifier.weight(1f), color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (active) Icon(Symbols.Check, t("Selected", "Seleccionado"), Modifier.size(17.dp), tint = Ink.Accent)
                    }
                    if (idx < ui.availableSources.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                    }
                }
            }

            if (ui.filter.hasActiveFilters) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Ink.Line)
                TextButton(vm::clearFilters) { Text(t("Reset all filters", "Restablecer todos los filtros"), color = Ink.Error) }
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
    val localMode by vm.localMode.collectAsStateWithLifecycle()
    val creating by vm.creatingCategory.collectAsStateWithLifecycle()
    val createError by vm.createCategoryError.collectAsStateWithLifecycle()
    var showCreateDialog by remember { mutableStateOf(false) }

    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(t("Shelves", "Estanterías"), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(ui.showAllShelf, role = Role.Switch, onValueChange = vm::setShowAllShelf)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(t("Show \"All\" shelf", "Mostrar estantería «Todo»"), style = MaterialTheme.typography.bodyMedium)
                    Text(t("Display a combined shelf across all categories", "Muestra una estantería combinada con todas las categorías"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(ui.showAllShelf, onCheckedChange = null)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line)
            ActionRow(
                t("New shelf", "Nueva estantería"),
                Symbols.Add,
                if (localMode) t("Create a new local shelf on this device", "Crea una nueva estantería local en este dispositivo")
                else t("Create a new category on Suwayomi", "Crea una nueva categoría en Suwayomi"),
            ) {
                vm.clearCreateCategoryError()
                showCreateDialog = true
            }
            if (ui.allCategories.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line)
                Text(
                    if (localMode) t("Visible local shelves", "Estanterías locales visibles")
                    else t("Visible Suwayomi categories", "Categorías visibles de Suwayomi"),
                    color = Ink.Accent,
                    style = MaterialTheme.typography.labelMedium,
                )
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
            title = { Text(t("New shelf", "Nueva estantería")) },
            text = {
                Column {
                    EditorialFormField(
                        value = shelfName,
                        onValueChange = {
                            shelfName = it.take(80)
                            if (createError != null) vm.clearCreateCategoryError()
                        },
                        label = t("Shelf name", "Nombre de la estantería"),
                        placeholder = t("Favorites", "Favoritos"),
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                        enabled = !creating,
                        isError = createError != null,
                        onSubmit = submit,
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
                        Text(t("Create", "Crear"))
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
                ) { Text(t("Cancel", "Cancelar")) }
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
    onImportLocalComic: () -> Unit = {},
    onAddLocalComicFolder: () -> Unit = {},
    dismiss: () -> Unit,
) {
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val localRepos by vm.localRepos.collectAsStateWithLifecycle()
    val localComicFolders by vm.localComicFolders.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val servers by vm.servers.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val downloadedChapters = remember(downloads) { downloads.map { it.chapter }.filter { it.isDownloaded && !it.isLocalComicFile } }
    val serverDownloadedCount by vm.serverDownloadedCount.collectAsStateWithLifecycle()
    val serverDownloadStatus by vm.serverDownloadStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val updater = (context.applicationContext as? DandelionApplication)?.appUpdater
    val updateState = updater?.state?.collectAsStateWithLifecycle()?.value ?: AppUpdateState.Idle
    val lang = LocalAppLanguage.current
    var activeSection by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showRemoveDownloads by remember { mutableStateOf(false) }
    var showServerQueue by remember { mutableStateOf(false) }
    var showLocalRepos by remember { mutableStateOf(false) }
    var confirmRemoveComicFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            vm.setNotifyNewChapters(true)
        } else {
            vm.message.value = tr("Notification permission denied", "Permiso de notificaciones denegado")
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

    val searchCatalog = remember(lang) {
        listOf(
            AndroidSettingsSearchHit("reading", tr("Fallback reader mode & background", "Modo de lectura y fondo", lang), tr("Reading", "Lectura", lang), "mode webtoon rtl ltr double page background black ink gray"),
            AndroidSettingsSearchHit("reading", tr("Brightness, tap zones, crop & notifications", "Brillo, zonas táctiles, recorte y avisos", lang), tr("Reading", "Lectura", lang), "brightness dimming tap zones crop borders landscape rtl awake incognito chapter notifications"),
            AndroidSettingsSearchHit("sources", tr("Local comic folders & file imports", "Carpetas de cómics locales e importaciones", lang), tr("Local files & sources", "Archivos y fuentes", lang), "local comic folder cbz cbr pdf epub import rescan"),
            AndroidSettingsSearchHit("sources", tr("Local mode, extension repos, Suwayomi & shelves", "Modo local, repositorios, Suwayomi y estanterías", lang), tr("Local files & sources", "Archivos y fuentes", lang), "local mode mihon tachiyomi extension repo suwayomi server pull refresh sync update shelf queue download remove"),
            AndroidSettingsSearchHit("appearance", tr("App theme, language, mini-HUD & haptics", "Tema de la app, idioma, mini-HUD y vibración", lang), tr("Appearance & HUD", "Apariencia y HUD", lang), "theme green purple oled dark ocean light language english español volume keys hud haptic"),
            AndroidSettingsSearchHit("updates", tr("Check for updates & version info", "Buscar actualizaciones y versión", lang), tr("Updates & about", "Actualizaciones", lang), "update github release version about"),
        )
    }

    val currentTitle = when (activeSection) {
        "reading" -> t("Reading", "Lectura")
        "sources" -> t("Local files & sources", "Archivos y fuentes")
        "appearance" -> t("Appearance & HUD", "Apariencia y HUD")
        "updates" -> t("Updates & about", "Actualizaciones")
        else -> t("Manga settings", "Ajustes de manga")
    }

    val localBytes = remember(downloadedChapters) { downloadedChapters.sumOf { it.localBytes } }
    val selectedShelfName = ui.visibleCategories.firstOrNull { it.id == ui.selectedCategoryId }?.name

    AndroidSettingsScaffold(
        title = currentTitle,
        onBack = {
            if (activeSection != null) activeSection = null else dismiss()
        },
    ) {
        when (activeSection) {
            null -> {
                AndroidSettingsSearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = t("Search settings…", "Buscar ajustes…"),
                )
                Spacer(Modifier.height(14.dp))

                val trimmed = searchQuery.trim()
                if (trimmed.isNotEmpty()) {
                    val needle = normalizeSearch(trimmed)
                    val hits = searchCatalog.filter { normalizeSearch("${it.title} ${it.groupLabel} ${it.keywords}").contains(needle) }
                    if (hits.isEmpty()) {
                        Text(
                            t("No settings matching \"$trimmed\"", "No hay ajustes que coincidan con «$trimmed»"),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        hits.forEachIndexed { idx, hit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        activeSection = hit.sectionKey
                                        searchQuery = ""
                                    }
                                    .padding(vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(hit.title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                                    Text(hit.groupLabel, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)
                                }
                                Icon(Symbols.Forward, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
                            }
                            if (idx < hits.lastIndex) {
                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                            }
                        }
                    }
                } else {
                    // Calm hairline-framed Reading Snapshot (aligned 1:1 with Books settings hub)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                dismiss()
                                onOpenStats()
                            }
                            .padding(vertical = 10.dp),
                    ) {
                        if (ui.allLibraryCount > 0) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                StatCell(ui.allLibraryCount.toString(), t("Series", "Series"), Modifier.weight(1f))
                                StatCell(ui.readingSeriesCount.toString(), t("Reading", "Leyendo"), Modifier.weight(1f))
                                StatCell(downloadedChapters.size.toString(), t("Downloaded", "Descargados"), Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Symbols.History, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(10.dp))
                            val historyHint = when {
                                history.totalDurationMs > 0L && history.streakDays > 0 ->
                                    t(
                                        "${formatReadingDuration(history.totalDurationMs)} read · ${history.streakDays}d streak",
                                        "${formatReadingDuration(history.totalDurationMs)} de lectura · racha de ${history.streakDays}d",
                                    )
                                history.totalDurationMs > 0L ->
                                    t(
                                        "${formatReadingDuration(history.totalDurationMs)} read · ${history.totalPagesRead} pages",
                                        "${formatReadingDuration(history.totalDurationMs)} de lectura · ${history.totalPagesRead} páginas",
                                    )
                                else -> t("Reading statistics & history", "Estadísticas e historial de lectura")
                            }
                            Text(historyHint, Modifier.weight(1f), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Symbols.Forward, t("Open reading history", "Abrir historial de lectura"), Modifier.size(15.dp), tint = Ink.Accent)
                        }
                    }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.48f), thickness = 0.5.dp)

                    val readingSub = buildList {
                        add(prefs.mangaReaderMode.localizedLabel())
                        add(prefs.mangaReaderBackground.localizedLabel())
                        if (prefs.mangaIncognito) add(t("Incognito", "Incógnito"))
                    }.joinToString(" · ")
                    val sourcesSub = buildList {
                        if (localComicFolders.isNotEmpty()) add(if (localComicFolders.size == 1) t("1 folder", "1 carpeta") else t("${localComicFolders.size} folders", "${localComicFolders.size} carpetas"))
                        if (prefs.mangaLocalMode) {
                            add(if (localRepos.isEmpty()) t("Local mode", "Modo local") else t("Local · ${localRepos.size} repo${if (localRepos.size == 1) "" else "s"}", "Local · ${localRepos.size} repo${if (localRepos.size == 1) "" else "s"}"))
                        } else {
                            add(connection?.displayName ?: t("No Suwayomi server", "Sin servidor Suwayomi"))
                        }
                    }.joinToString(" · ")
                    val appearanceSub = "${prefs.appTheme.localizedLabel()} · ${prefs.appLanguage.nativeLabel}"
                    val updateSub = when (updateState) {
                        is AppUpdateState.UpdateAvailable -> t("v${updateState.release.version} available", "v${updateState.release.version} disponible")
                        is AppUpdateState.Downloading -> t("Downloading…", "Descargando…")
                        else -> "v${BuildConfig.VERSION_NAME} · ${t("Check for updates", "Buscar actualizaciones")}"
                    }

                    AndroidSettingsHubRow(Symbols.Manga, t("Reading", "Lectura"), readingSub) { activeSection = "reading" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.Folder, t("Local files & sources", "Archivos y fuentes"), sourcesSub) { activeSection = "sources" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.Contrast, t("Appearance & HUD", "Apariencia y HUD"), appearanceSub) { activeSection = "appearance" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.CloudUpdate, t("Updates & about", "Actualizaciones"), updateSub, accentSubtitle = updateState is AppUpdateState.UpdateAvailable) { activeSection = "updates" }
                }
            }

            "reading" -> {
                AndroidMangaReadingPreview(
                    mode = prefs.mangaReaderMode,
                    background = prefs.mangaReaderBackground,
                    dimming = prefs.mangaDimming,
                    rtlSpreads = prefs.mangaDoublePageRtl,
                    miniHud = prefs.readerMiniHud,
                )
                Spacer(Modifier.height(20.dp))
                AndroidSettingsEyebrow(t("Fallback reader mode", "Modo de lectura alternativo"))
                Spacer(Modifier.height(8.dp))
                MangaReaderModePicker(prefs.mangaReaderMode, vm::setDefaultReaderMode)
                Spacer(Modifier.height(6.dp))
                Text(
                    t(
                        "Manhwa/Manhua shelves default to Webtoon; Manga defaults to Paged (RTL).",
                        "Las estanterías de Manhwa/Manhua usan Webtoon por defecto; Manga usa Paginado (D→I).",
                    ),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )

                Spacer(Modifier.height(20.dp))
                AndroidSettingsEyebrow(t("Reader background", "Fondo del lector"))
                Spacer(Modifier.height(8.dp))
                MangaBackgroundPicker(prefs.mangaReaderBackground, vm::setReaderBackground)

                Spacer(Modifier.height(20.dp))
                AndroidDimmingControlRow(
                    dimming = prefs.mangaDimming,
                    onDimmingChange = vm::setMangaDimming,
                )

                HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
                AndroidSettingsEyebrow(t("Behavior & comfort", "Comportamiento y comodidad"))
                Spacer(Modifier.height(4.dp))
                ReaderSettingsSwitchRow(
                    t("Tap zones", "Zonas táctiles"),
                    t("Tap left/right edges to turn pages", "Pulsa los bordes izquierdo o derecho para pasar página"),
                    prefs.mangaTapZones,
                    vm::setTapZones,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(
                    t("Crop white borders", "Recortar bordes blancos"),
                    t("Trim empty margins around comic pages", "Recorta los márgenes vacíos de las páginas"),
                    prefs.mangaCropBorders,
                    vm::setCropBorders,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(
                    t("Double-page in landscape", "Doble página en horizontal"),
                    t("Auto-pair pages side-by-side on wide screens", "Empareja páginas automáticamente en pantallas anchas"),
                    prefs.mangaDoublePageLandscape,
                    vm::setDoublePageLandscape,
                )
                if (prefs.mangaReaderMode == MangaReaderMode.DOUBLE_PAGE || prefs.mangaDoublePageLandscape) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                    ReaderSettingsSwitchRow(
                        t("Right-to-left spreads", "Doble página de derecha a izquierda"),
                        t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"),
                        prefs.mangaDoublePageRtl,
                        vm::setDoublePageRtl,
                    )
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(
                    t("Keep screen awake", "Mantener pantalla encendida"),
                    t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"),
                    prefs.keepAwake,
                    vm::setKeepAwake,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(
                    t("Incognito mode", "Modo incógnito"),
                    if (prefs.mangaLocalMode) t("Pauses reading history while browsing and reading", "Pausa el historial de lectura al explorar y leer")
                    else t("Pauses reading history and Suwayomi progress sync", "Pausa el historial de lectura y la sincronización de progreso con Suwayomi"),
                    prefs.mangaIncognito,
                    vm::setIncognito,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(
                    t("New chapter notifications", "Notificaciones de nuevos capítulos"),
                    t("Notify when library updates find new releases", "Avisa cuando las actualizaciones encuentren capítulos nuevos"),
                    prefs.mangaNotifyNewChapters,
                    toggleNotifications,
                )
            }

            "sources" -> {
                AndroidSettingsEyebrow(t("Local files & folders", "Archivos y carpetas locales"))
                Spacer(Modifier.height(8.dp))
                if (localComicFolders.isEmpty()) {
                    Text(
                        t(
                            "Import individual CBZ, CBR, PDF, or EPUB comics, or add a folder to scan subfolders automatically when pulling down to refresh.",
                            "Importa cómics CBZ, CBR, PDF o EPUB individuales, o añade una carpeta para escanear subcarpetas automáticamente al deslizar para actualizar.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(6.dp))
                } else {
                    localComicFolders.forEachIndexed { idx, folder ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Symbols.Folder, null, Modifier.size(19.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(folder.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val countText = LocalComicSupport.formatComicCount(folder.bookCount, lang)
                                val subtitle = folder.lastError ?: listOf(countText, folder.pathLabel).filter { it.isNotBlank() }.joinToString(" · ")
                                Text(subtitle, color = if (folder.lastError != null) Ink.Error else Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { confirmRemoveComicFolder = folder }) {
                                Icon(Symbols.Delete, t("Remove folder", "Quitar carpeta"), Modifier.size(18.dp), tint = Ink.Muted)
                            }
                        }
                        if (idx < localComicFolders.lastIndex) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                }
                ActionRow(
                    t("Import local comic", "Importar cómic local"),
                    Symbols.File,
                    t("Open CBZ, CBR, PDF, or EPUB files from this device", "Abre archivos CBZ, CBR, PDF o EPUB desde este dispositivo"),
                ) { onImportLocalComic() }
                ActionRow(
                    t("Add local comic folder", "Añadir carpeta local de cómics"),
                    Symbols.FolderAdd,
                    t("Scan a folder and subfolders for CBZ, CBR, PDF & EPUB", "Escanea una carpeta y subcarpetas con CBZ, CBR, PDF y EPUB"),
                ) { onAddLocalComicFolder() }
                if (localComicFolders.isNotEmpty()) {
                    ActionRow(
                        t("Rescan comic folders", "Reescanear carpetas de cómics"),
                        Symbols.Refresh,
                        t("Also runs when pulling down in Library", "También se ejecuta al deslizar en la Biblioteca"),
                    ) { dismiss(); vm.rescanLocalComicFolders() }
                }

                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                AndroidSettingsEyebrow(t("Library & sources", "Biblioteca y fuentes"))
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(prefs.mangaLocalMode, role = Role.Switch) { enabled ->
                            vm.setLocalMode(enabled)
                            if (!enabled && connection == null) dismiss()
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MangaModeIcon(
                        localMode = prefs.mangaLocalMode,
                        tint = if (prefs.mangaLocalMode) Ink.Accent else Ink.Muted,
                        size = 22.dp,
                        badgeRingColor = Ink.Background,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(t("Local mode", "Modo local"), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            t(
                                "Run Mihon extensions directly on this device without a Suwayomi server",
                                "Ejecuta extensiones Mihon directamente en este dispositivo sin servidor Suwayomi",
                            ),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(prefs.mangaLocalMode, onCheckedChange = null)
                }

                if (prefs.mangaLocalMode) {
                    val repoSub = if (localRepos.isEmpty()) {
                        t("Add a repository URL to install sources", "Añade la URL de un repositorio para instalar fuentes")
                    } else if (localRepos.size == 1) {
                        t("1 repository · ${localRepos.first().name}", "1 repositorio · ${localRepos.first().name}")
                    } else {
                        t("${localRepos.size} repositories configured", "${localRepos.size} repositorios configurados")
                    }
                    ActionRow(t("Extension repositories", "Repositorios de extensiones"), Symbols.Extensions, repoSub) {
                        showLocalRepos = true
                    }
                    ActionRow(t("Manage shelves", "Gestionar estanterías"), Symbols.Shelf) { dismiss(); onManageShelves() }
                    val checkScopeSub = if (selectedShelfName != null) {
                        t(
                            "Rechecks installed sources for \"$selectedShelfName\" shelf",
                            "Comprueba tus fuentes instaladas para la estantería «$selectedShelfName»",
                        )
                    } else {
                        t(
                            "Rechecks installed sources for all series in your local library",
                            "Comprueba tus fuentes instaladas para todas las series de tu biblioteca local",
                        )
                    }
                    ActionRow(t("Check sources for updates", "Buscar novedades en fuentes"), Symbols.Updates, checkScopeSub) {
                        vm.triggerServerLibraryUpdate(ui.selectedCategoryId)
                        dismiss()
                    }
                    val localDlSub = if (downloadedChapters.isNotEmpty()) {
                        if (downloadedChapters.size == 1) t("1 chapter · ${formatBytes(localBytes)} on this device", "1 capítulo · ${formatBytes(localBytes)} en este dispositivo")
                        else t("${downloadedChapters.size} chapters · ${formatBytes(localBytes)} on this device", "${downloadedChapters.size} capítulos · ${formatBytes(localBytes)} en este dispositivo")
                    } else {
                        t("Clear offline chapters saved on this device", "Borra los capítulos sin conexión guardados en este dispositivo")
                    }
                    ActionRow(t("Remove all downloads", "Eliminar todas las descargas"), Symbols.Delete, localDlSub) {
                        showRemoveDownloads = true
                    }
                } else {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
                    if (connection == null) {
                        Text(t("No Suwayomi server connected", "Ningún servidor Suwayomi conectado"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                        ActionRow(t("Connect Suwayomi", "Conectar Suwayomi"), Symbols.Server) { dismiss(); vm.addServer(true) }
                    } else {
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
                                    if (active) Icon(Symbols.Check, t("Active server", "Servidor activo"), Modifier.size(18.dp), tint = Ink.Accent)
                                }
                            }
                            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Ink.Accent))
                                Text(connection!!.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                            }
                            val routeHint = if (connection!!.allRoutes.size > 1) t("${connection!!.endpoint} · ${connection!!.allRoutes.size} routes", "${connection!!.endpoint} · ${connection!!.allRoutes.size} rutas") else connection!!.endpoint
                            Text("$routeHint · ${connection!!.authMode.localizedLabel()}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        }

                        ActionRow(t("Edit Suwayomi server", "Editar servidor Suwayomi"), Symbols.Server) { dismiss(); vm.editConnection(true) }
                        ActionRow(t("Add Suwayomi server", "Añadir servidor Suwayomi"), Symbols.Add) { dismiss(); vm.addServer(true) }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                        ReaderSettingsSwitchRow(
                            title = t("Update Suwayomi on pull to refresh", "Actualizar Suwayomi al deslizar"),
                            subtitle = if (prefs.mangaPullUpdatesServer) {
                                t("Updates sources on Suwayomi, then syncs your library", "Actualiza las fuentes en Suwayomi y luego sincroniza tu biblioteca")
                            } else {
                                t("Only syncs your library with Suwayomi", "Solo sincroniza tu biblioteca con Suwayomi")
                            },
                            checked = prefs.mangaPullUpdatesServer,
                            onCheckedChange = vm::setPullUpdatesServer,
                        )
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                        ActionRow(t("Manage shelves", "Gestionar estanterías"), Symbols.Shelf) { dismiss(); onManageShelves() }
                        val serverQueueSub = if (serverDownloadStatus.queue.isNotEmpty()) {
                            t(
                                "${serverDownloadStatus.queue.size} queued · ${if (serverDownloadStatus.isRunning) "Running" else "Paused"}",
                                "${serverDownloadStatus.queue.size} en cola · ${if (serverDownloadStatus.isRunning) "En ejecución" else "En pausa"}",
                            )
                        } else {
                            t("Inspect, pause, resume, or clear server downloads", "Revisa, pausa, reanuda o vacía las descargas del servidor")
                        }
                        ActionRow(t("Server download queue", "Cola de descargas del servidor"), Symbols.Download, serverQueueSub) {
                            vm.refreshServerDownloadStatus()
                            showServerQueue = true
                        }
                        val updateScopeSub = if (selectedShelfName != null) {
                            t(
                                "Checks \"$selectedShelfName\" shelf on Suwayomi for new chapters",
                                "Busca nuevos capítulos en la estantería «$selectedShelfName» de Suwayomi",
                            )
                        } else {
                            t(
                                "Checks your full Suwayomi library for new chapters",
                                "Busca nuevos capítulos en toda tu biblioteca de Suwayomi",
                            )
                        }
                        ActionRow(t("Trigger server library update", "Actualizar biblioteca en el servidor"), Symbols.Updates, updateScopeSub) {
                            vm.triggerServerLibraryUpdate(ui.selectedCategoryId)
                            dismiss()
                        }
                        val removeDownloadsSub = when {
                            downloadedChapters.isNotEmpty() && serverDownloadedCount > 0 ->
                                t(
                                    "${downloadedChapters.size} on device (${formatBytes(localBytes)}) · $serverDownloadedCount on server",
                                    "${downloadedChapters.size} en el dispositivo (${formatBytes(localBytes)}) · $serverDownloadedCount en el servidor",
                                )
                            downloadedChapters.isNotEmpty() ->
                                if (downloadedChapters.size == 1) t("1 chapter · ${formatBytes(localBytes)} on device", "1 capítulo · ${formatBytes(localBytes)} en el dispositivo")
                                else t("${downloadedChapters.size} chapters · ${formatBytes(localBytes)} on device", "${downloadedChapters.size} capítulos · ${formatBytes(localBytes)} en el dispositivo")
                            serverDownloadedCount > 0 ->
                                t("$serverDownloadedCount cached on server", "$serverDownloadedCount en caché en el servidor")
                            else -> t("Clear device or server downloads", "Borra las descargas del dispositivo o del servidor")
                        }
                        ActionRow(t("Remove all downloads", "Eliminar todas las descargas"), Symbols.Delete, removeDownloadsSub) {
                            showRemoveDownloads = true
                        }
                    }
                }
            }

            "appearance" -> {
                GlobalAppearanceSection(
                    prefs = prefs,
                    onSelectTheme = vm::setAppTheme,
                    onSelectLanguage = vm::setAppLanguage,
                    onVolumeKeyNav = vm::setVolumeKeyNavigation,
                    onReaderMiniHud = vm::setReaderMiniHud,
                    onHapticChapterSwipe = vm::setHapticChapterSwipe,
                )
            }

            "updates" -> {
                if (updater != null) {
                    CheckForUpdatesRow(
                        state = updateState,
                        currentVersion = BuildConfig.VERSION_NAME,
                        onCheck = updater::checkForUpdates,
                        onInstall = updater::downloadAndInstall,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                }
                AboutSettingsSection()
            }
        }
    }

    confirmRemoveComicFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { confirmRemoveComicFolder = null },
            title = { Text(t("Remove comic folder?", "¿Quitar carpeta de cómics?")) },
            text = {
                Text(
                    t(
                        "Remove \"${folder.displayName}\" from Dandelion Reader? Comics imported from this folder will be removed from your library, while the original files on your device stay untouched.",
                        "¿Quitar \"${folder.displayName}\" de Dandelion Reader? Los cómics importados desde esta carpeta se eliminarán de tu biblioteca, mientras los archivos originales de tu dispositivo permanecerán intactos.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoveComicFolder = null
                        vm.removeLocalComicFolder(folder.id)
                    },
                ) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveComicFolder = null }) { Text(t("Cancel", "Cancelar")) }
            },
            containerColor = Ink.Surface,
        )
    }

    if (showRemoveDownloads) {
        RemoveMangaDownloadsSheet(
            localCount = downloadedChapters.size,
            localBytes = downloadedChapters.sumOf { it.localBytes },
            serverCount = if (prefs.mangaLocalMode) 0 else serverDownloadedCount,
            hasServer = !prefs.mangaLocalMode && connection != null,
            onClearLocal = vm::deleteAllLocalDownloads,
            onClearServer = vm::deleteAllServerDownloads,
            dismiss = { showRemoveDownloads = false },
        )
    }

    if (showServerQueue && !prefs.mangaLocalMode) {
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

    if (showLocalRepos) {
        LocalExtensionReposSheet(
            vm = vm,
            dismiss = { showLocalRepos = false },
        )
    }
}

@Composable
private fun SeriesActionBarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) Ink.Accent else Ink.Muted,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            color = if (active) Ink.Accent else Ink.Text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MangaBackgroundPicker(selected: MangaBackground, onSelect: (MangaBackground) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        MangaBackground.entries.forEachIndexed { idx, bg ->
            val active = bg == selected
            val fill = when (bg) {
                MangaBackground.INK -> Ink.Background
                MangaBackground.DARK_INK -> Color(0xFF0D1011)
                MangaBackground.BLACK -> Color.Black
                MangaBackground.GRAY -> Color(0xFF1E2224)
            }
            val ring = if (active) Ink.Accent else Ink.Line
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 50.dp)
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(bg) }
                    .semantics { this.selected = active }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(fill).border(1.2.dp, ring, CircleShape))
                Spacer(Modifier.height(5.dp))
                Text(
                    bg.localizedLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) Ink.Accent else Ink.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < MangaBackground.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
fun MangaReaderModePicker(selected: MangaReaderMode, onSelect: (MangaReaderMode) -> Unit) {
    val rows = remember { MangaReaderMode.entries.chunked(2) }
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
    ) {
        rows.forEachIndexed { rowIdx, pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                pair.forEachIndexed { colIdx, mode ->
                    val active = mode == selected
                    val icon = when (mode) {
                        MangaReaderMode.WEBTOON -> Symbols.Webtoon
                        MangaReaderMode.PAGED_RTL -> Symbols.Book
                        MangaReaderMode.PAGED_LTR -> Symbols.Book
                        MangaReaderMode.DOUBLE_PAGE -> Symbols.DoublePage
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 48.dp)
                            .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable(role = Role.Tab) { onSelect(mode) }
                            .semantics { this.selected = active }
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, null, Modifier.size(17.dp), tint = if (active) Ink.Accent else Ink.Muted)
                        Spacer(Modifier.width(7.dp))
                        Text(
                            mode.localizedLabel(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) Ink.Accent else Ink.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (colIdx < pair.lastIndex) {
                        VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
            if (rowIdx < rows.lastIndex) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}
