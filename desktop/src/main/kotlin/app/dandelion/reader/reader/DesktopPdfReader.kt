package app.dandelion.reader.reader

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.ui.DesktopActionRow
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.ResizablePanelDivider
import app.dandelion.reader.ui.Symbols
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ReaderLeftTab(val label: String) {
    TOC("Contents"),
    BOOKMARKS("Bookmarks"),
    SEARCH("Search"),
    DISPLAY("Display"),
}

@Composable
private fun ReaderLeftTab.localizedLabel(): String = when (this) {
    ReaderLeftTab.TOC -> t("Contents", "Índice")
    ReaderLeftTab.BOOKMARKS -> t("Bookmarks", "Marcadores")
    ReaderLeftTab.SEARCH -> t("Search", "Buscar")
    ReaderLeftTab.DISPLAY -> t("Display", "Visualización")
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopPdfReader(
    book: BookEntity,
    pdfFile: File,
    initialProgress: ReadingProgress?,
    preferences: DesktopAppPreferences,
    db: DesktopDatabase?,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onSaveProgress: (ReadingProgress) -> Unit,
    onRecordSession: (ReadingSessionEntity) -> Unit,
    onToggleFullscreen: () -> Unit,
    onClose: () -> Unit,
    initialLeftPanelTab: ReaderLeftTab? = null,
    initialLeftPanelOpen: Boolean? = null,
    initialSearchQuery: String = "",
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val focusRequester = remember { FocusRequester() }

    var engine by remember(pdfFile) { mutableStateOf<DesktopPdfEngine?>(null) }
    var loadError by remember(pdfFile) { mutableStateOf<String?>(null) }
    var toc by remember(pdfFile) { mutableStateOf<List<TocEntry>>(emptyList()) }
    var bookmarks by remember(book.id) { mutableStateOf(db?.queryBookmarks(book.id).orEmpty()) }

    var mode by remember { mutableStateOf(initialProgress?.mode ?: preferences.mode) }
    var pageTheme by remember { mutableStateOf(preferences.pageTheme) }
    var cropMargins by remember { mutableStateOf(preferences.cropMargins) }
    var dimming by remember { mutableStateOf(preferences.pdfDimming) }
    var doublePageRtl by remember { mutableStateOf(preferences.pdfDoublePageRtl) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var progressBarPosition by remember { mutableStateOf(preferences.readerProgressBarPosition) }

    var currentPage by remember { mutableStateOf((initialProgress?.page ?: 0).coerceAtLeast(0)) }
    var zoom by remember { mutableStateOf(1f) }
    var leftPanelOpen by remember { mutableStateOf(initialLeftPanelOpen ?: preferences.readerLeftPanelOpen) }
    var leftTab by remember { mutableStateOf(initialLeftPanelTab ?: ReaderLeftTab.TOC) }
    var returnPage by remember { mutableStateOf<Int?>(null) }
    var showJumpDialog by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf(initialSearchQuery) }
    var searchResults by remember { mutableStateOf<List<PdfSearchMatch>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var activeSearchIdx by remember { mutableStateOf(-1) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    var selectedText by remember { mutableStateOf<String?>(null) }
    var selectedBounds by remember { mutableStateOf<Pair<Int, List<NormalizedRect>>?>(null) }
    var toastMessage by remember { mutableStateOf<String?>(null) }

    val sessionStartMs = remember(book.id) { System.currentTimeMillis() }
    val sessionStartPage = remember(book.id) { currentPage }
    val visitedPages = remember(book.id) { mutableSetOf(currentPage) }
    var wide by remember { mutableStateOf(false) }
    var lastPageWidthPx by remember { mutableStateOf(0) }
    val paired = mode.isDoublePage || (mode.isPaged && preferences.pdfDoublePageAutoWide && wide)

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    LaunchedEffect(pdfFile) {
        loadError = null
        runCatching {
            val opened = DesktopPdfEngine.open(book.id, pdfFile, db)
            engine = opened
            currentPage = currentPage.coerceIn(0, (opened.pageCount - 1).coerceAtLeast(0))
            toc = opened.extractToc()
            if (initialSearchQuery.isNotBlank()) {
                searchResults = opened.searchText(initialSearchQuery)
                activeSearchIdx = if (searchResults.isNotEmpty()) 0 else -1
            }
        }.onFailure { loadError = it.message ?: tr("Unable to open PDF.", "No se puede abrir el PDF.") }
    }

    val useLcdText = pageTheme == PageTheme.ORIGINAL || pageTheme == PageTheme.SEPIA
    LaunchedEffect(engine, currentPage, cropMargins, paired, lastPageWidthPx, useLcdText) {
        val eng = engine ?: return@LaunchedEffect
        // Brief yield so the currently visible page(s) claim renderLock first, then
        // pre-render adjacent pages at exact display pixel width so page turns are instant and crisp.
        delay(40L)
        val prefetchWidth = if (lastPageWidthPx > 0) lastPageWidthPx else 720
        val neighbors = if (paired) {
            listOf(currentPage + 2, currentPage + 3, currentPage - 1, currentPage - 2)
        } else {
            listOf(currentPage + 1, currentPage - 1, currentPage + 2)
        }.distinct().filter { it in 0 until eng.pageCount }
        for (p in neighbors) {
            if (!eng.hasExactCachedBitmapForWidth(p, prefetchWidth, cropMargins, lcdText = useLcdText)) {
                runCatching {
                    eng.renderPageForDisplay(p, targetWidthPx = prefetchWidth, cropEnabled = cropMargins, lcdText = useLcdText)
                }
            }
        }
    }

    LaunchedEffect(preferences.keepAwake) {
        WindowsPlatform.setKeepAwake(preferences.keepAwake)
    }

    DisposableEffect(book.id) {
        onDispose {
            WindowsPlatform.setKeepAwake(false)
            val eng = engine
            if (eng != null) {
                val now = System.currentTimeMillis()
                onSaveProgress(
                    ReadingProgress(
                        bookId = book.id,
                        page = currentPage.coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0)),
                        pageCount = eng.pageCount,
                        mode = mode,
                        started = true,
                        finished = currentPage >= eng.pageCount - 1,
                        lastRead = now,
                    ),
                )
                val dur = now - sessionStartMs
                if (dur >= 5_000L) {
                    onRecordSession(
                        ReadingSessionEntity(
                            bookId = book.id,
                            bookTitle = book.title,
                            startedAt = sessionStartMs,
                            endedAt = now,
                            durationMs = dur,
                            pagesRead = visitedPages.size.coerceAtLeast(1),
                            startPage = sessionStartPage,
                            endPage = currentPage,
                            dayKey = localDayKey(now),
                        ),
                    )
                }
                eng.close()
            }
        }
    }

    LaunchedEffect(currentPage, mode, engine) {
        val eng = engine ?: return@LaunchedEffect
        visitedPages += currentPage
        onSaveProgress(
            ReadingProgress(
                bookId = book.id,
                page = currentPage.coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0)),
                pageCount = eng.pageCount,
                mode = mode,
                started = true,
                finished = currentPage >= eng.pageCount - 1,
                lastRead = System.currentTimeMillis(),
            ),
        )
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_200L)
            toastMessage = null
        }
    }

    val eng = engine
    val pageCount = eng?.pageCount ?: 0
    val spreads = remember(eng, paired) {
        if (eng == null) emptyList()
        else if (paired) {
            DesktopTilingMath.pairDoublePages(eng.pages.map { it.width.roundToInt() to it.height.roundToInt() })
        } else {
            (0 until eng.pageCount).map { DoublePageSpread(listOf(it)) }
        }
    }
    val currentSlot = remember(spreads, currentPage) {
        spreads.indexOfFirst { currentPage in it.pageIndices }.coerceAtLeast(0)
    }

    fun jumpToPage(target: Int, recordReturn: Boolean = false) {
        if (pageCount <= 0) return
        val clamped = target.coerceIn(0, pageCount - 1)
        if (recordReturn && clamped != currentPage) returnPage = currentPage
        currentPage = clamped
        selectedText = null
        selectedBounds = null
    }

    fun stepPage(delta: Int) {
        if (pageCount <= 0) return
        if (paired && spreads.isNotEmpty()) {
            val nextSlot = (currentSlot + delta).coerceIn(0, spreads.lastIndex)
            currentPage = spreads[nextSlot].primaryPage
        } else {
            currentPage = (currentPage + delta).coerceIn(0, pageCount - 1)
        }
        selectedText = null
        selectedBounds = null
    }

    fun toggleBookmark() {
        if (db == null || pageCount <= 0) return
        val exists = bookmarks.any { it.page == currentPage }
        if (exists) {
            db.deleteBookmark(book.id, currentPage)
            toastMessage = tr("Removed bookmark on page ${currentPage + 1}", "Marcador eliminado en la página ${currentPage + 1}")
        } else {
            val activeToc = toc.lastOrNull { it.page <= currentPage }?.title.orEmpty()
            db.putBookmark(PdfBookmarkEntity(book.id, currentPage, activeToc.ifBlank { tr("Page ${currentPage + 1}", "Página ${currentPage + 1}") }))
            toastMessage = tr("Bookmarked page ${currentPage + 1}", "Página ${currentPage + 1} marcada")
        }
        bookmarks = db.queryBookmarks(book.id)
    }

    val isBookmarked = bookmarks.any { it.page == currentPage }
    val activeTocTitle = remember(toc, currentPage) { toc.lastOrNull { it.page <= currentPage }?.title }
    val backdrop = DesktopPageThemeFilter.backdropColor(pageTheme)
    val isRtlMode = mode == ReadingMode.BOOK_RTL || (paired && doublePageRtl)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(backdrop)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    ev.isCtrlPressed && ev.key == Key.F -> {
                        leftPanelOpen = true
                        leftTab = ReaderLeftTab.SEARCH
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.C && !selectedText.isNullOrBlank() -> {
                        clipboard.setText(AnnotatedString(selectedText!!))
                        toastMessage = tr("Copied selection", "Selección copiada")
                        true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> {
                        zoom = (zoom + 0.15f).coerceAtMost(4.0f); true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> {
                        zoom = (zoom - 0.15f).coerceAtLeast(0.5f); true
                    }
                    ev.isCtrlPressed && ev.key == Key.Zero -> {
                        zoom = 1f; true
                    }
                    ev.key == Key.F11 -> {
                        onToggleFullscreen(); true
                    }
                    ev.key == Key.Escape -> {
                        if (selectedText != null) {
                            selectedText = null; selectedBounds = null
                        } else {
                            onClose()
                        }
                        true
                    }
                    ev.key == Key.DirectionRight || ev.key == Key.PageDown || ev.key == Key.Spacebar -> {
                        stepPage(if (isRtlMode) -1 else 1); true
                    }
                    ev.key == Key.DirectionLeft || ev.key == Key.PageUp -> {
                        stepPage(if (isRtlMode) 1 else -1); true
                    }
                    ev.key == Key.Home -> {
                        jumpToPage(0); true
                    }
                    ev.key == Key.MoveEnd -> {
                        jumpToPage(pageCount - 1); true
                    }
                    else -> false
                }
            },
    ) {
        // =====================================================================
        // Left Column Tool Strip (all reader actions moved to left column!)
        // =====================================================================
        Surface(
            color = Ink.Surface,
            modifier = Modifier.width(56.dp).fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ReaderRailIconButton(Symbols.Back, t("Back to library (Esc)", "Volver a la biblioteca (Esc)"), onClick = onClose)
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                ReaderRailIconButton(
                    icon = Symbols.Toc,
                    tooltip = t("Table of Contents", "Índice"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.TOC,
                    onClick = {
                        if (leftPanelOpen && leftTab == ReaderLeftTab.TOC) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = ReaderLeftTab.TOC }
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Bookmark,
                    tooltip = t("Bookmarks", "Marcadores"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.BOOKMARKS,
                    onClick = {
                        if (leftPanelOpen && leftTab == ReaderLeftTab.BOOKMARKS) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = ReaderLeftTab.BOOKMARKS }
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Search,
                    tooltip = t("Search in book (Ctrl+F)", "Buscar en el libro (Ctrl+F)"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.SEARCH,
                    onClick = {
                        if (leftPanelOpen && leftTab == ReaderLeftTab.SEARCH) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = ReaderLeftTab.SEARCH }
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Settings,
                    tooltip = t("Reading & Display settings", "Ajustes de lectura y visualización"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.DISPLAY,
                    onClick = {
                        if (leftPanelOpen && leftTab == ReaderLeftTab.DISPLAY) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = ReaderLeftTab.DISPLAY }
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)

                // Quick mode cycle
                val modeIcon = when (mode) {
                    ReadingMode.CONTINUOUS -> Symbols.Continuous
                    ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                    else -> Symbols.Book
                }
                ReaderRailIconButton(
                    icon = modeIcon,
                    tooltip = t("Mode: ${mode.localizedLabel()}", "Modo: ${mode.localizedLabel()}"),
                    onClick = {
                        val values = ReadingMode.entries
                        mode = values[(values.indexOf(mode) + 1) % values.size]
                        onUpdatePreferences { it.copy(mode = mode) }
                        val modeLabel = SharedLabels.readingMode(mode.name)
                        toastMessage = tr("Mode: $modeLabel", "Modo: $modeLabel")
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Contrast,
                    tooltip = t("Page theme: ${pageTheme.localizedLabel()}", "Tema de página: ${pageTheme.localizedLabel()}"),
                    onClick = {
                        val values = PageTheme.entries
                        pageTheme = values[(values.indexOf(pageTheme) + 1) % values.size]
                        onUpdatePreferences { it.copy(pageTheme = pageTheme) }
                        val themeLabel = SharedLabels.pageTheme(pageTheme.name)
                        toastMessage = tr("Page theme: $themeLabel", "Tema de página: $themeLabel")
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Crop,
                    tooltip = if (cropMargins) t("Margin crop: On", "Recorte de márgenes: Activado") else t("Margin crop: Off", "Recorte de márgenes: Desactivado"),
                    active = cropMargins,
                    onClick = {
                        cropMargins = !cropMargins
                        onUpdatePreferences { it.copy(cropMargins = cropMargins) }
                    },
                )
                ReaderRailIconButton(
                    icon = if (isBookmarked) Symbols.Check else Symbols.Pin,
                    tooltip = if (isBookmarked) t("Remove bookmark", "Quitar marcador") else t("Bookmark page", "Marcar página"),
                    active = isBookmarked,
                    onClick = { toggleBookmark() },
                )

                Spacer(Modifier.weight(1f))

                // Zoom controls & File actions
                Text(
                    text = "${(zoom * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                    modifier = Modifier.clickable { zoom = 1f }.padding(vertical = 2.dp),
                )
                ReaderRailIconButton(Symbols.Add, t("Zoom in (Ctrl++)", "Acercar (Ctrl++)"), onClick = { zoom = (zoom + 0.15f).coerceAtMost(4f) })
                ReaderRailIconButton(Symbols.Minus, t("Zoom out (Ctrl+-)", "Alejar (Ctrl+-)"), onClick = { zoom = (zoom - 0.15f).coerceAtLeast(0.5f) })
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                ReaderRailIconButton(Symbols.Export, t("Reveal PDF in Explorer", "Mostrar PDF en el explorador"), onClick = { WindowsPlatform.openInFileManager(pdfFile) })
            }
        }
        VerticalDivider(color = Ink.Line)

        // =====================================================================
        // Docked Left Panel (TOC / Bookmarks / Search / Display) — resizable
        // =====================================================================
        if (leftPanelOpen) {
            var leftPanelWidthDp by remember(preferences.readerPanelWidthDp) {
                mutableStateOf(preferences.effectiveReaderPanelWidthDp.toFloat())
            }
            Surface(
                color = Ink.Background,
                modifier = Modifier.width(leftPanelWidthDp.dp).fillMaxHeight(),
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = book.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink.Text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = leftTab.localizedLabel() + if (pageCount > 0) " · ${t("Page ${currentPage + 1} / $pageCount", "Página ${currentPage + 1} / $pageCount")}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                        }
                        IconButton(onClick = { leftPanelOpen = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Close, contentDescription = t("Close panel", "Cerrar panel"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = Ink.Line)
                    Spacer(Modifier.height(12.dp))

                    when (leftTab) {
                        ReaderLeftTab.TOC -> {
                            if (toc.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(t("No table of contents in this PDF.", "Este PDF no contiene índice."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                }
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    items(toc) { entry ->
                                        val active = entry.title == activeTocTitle && entry.page <= currentPage
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (active) Ink.Raised else Color.Transparent)
                                                .clickable { jumpToPage(entry.page, recordReturn = true) }
                                                .padding(start = (10 + entry.depth * 14).dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = entry.title,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (active) Ink.Accent else Ink.Text,
                                                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text("${entry.page + 1}", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                        }
                                    }
                                }
                            }
                        }

                        ReaderLeftTab.BOOKMARKS -> {
                            Button(
                                onClick = { toggleBookmark() },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Ink.Raised, contentColor = Ink.Accent),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Symbols.Bookmark, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (isBookmarked) {
                                        t("Remove bookmark (p. ${currentPage + 1})", "Quitar marcador (pág. ${currentPage + 1})")
                                    } else {
                                        t("Bookmark page ${currentPage + 1}", "Marcar página ${currentPage + 1}")
                                    },
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            if (bookmarks.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(t("No bookmarks yet.", "Todavía no hay marcadores."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                }
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(bookmarks) { bm ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Ink.Surface)
                                                .clickable { jumpToPage(bm.page, recordReturn = true) }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(bm.label.ifBlank { t("Page ${bm.page + 1}", "Página ${bm.page + 1}") }, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(t("Page ${bm.page + 1}", "Página ${bm.page + 1}"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                            }
                                            IconButton(
                                                onClick = {
                                                    db?.deleteBookmark(book.id, bm.page)
                                                    bookmarks = db?.queryBookmarks(book.id).orEmpty()
                                                },
                                                modifier = Modifier.size(26.dp),
                                            ) {
                                                Icon(Symbols.Delete, t("Remove", "Eliminar"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        ReaderLeftTab.SEARCH -> {
                            app.dandelion.reader.ui.DesktopSearchBar(
                                value = searchQuery,
                                onValueChange = { q ->
                                    searchQuery = q
                                    searchJob?.cancel()
                                    val e = engine
                                    if (e == null || q.trim().length < 2) {
                                        searchResults = emptyList()
                                        activeSearchIdx = -1
                                        searching = false
                                    } else {
                                        searching = true
                                        searchJob = scope.launch {
                                            delay(180L)
                                            val matches = e.searchText(q)
                                            searchResults = matches
                                            activeSearchIdx = if (matches.isNotEmpty()) 0 else -1
                                            searching = false
                                        }
                                    }
                                },
                                placeholder = t("Search in document…", "Buscar en el documento…"),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = when {
                                    searching -> t("Searching…", "Buscando…")
                                    searchQuery.trim().length < 2 -> t("Type at least 2 characters", "Escribe al menos 2 caracteres")
                                    searchResults.isEmpty() -> t("No matches found", "No se han encontrado coincidencias")
                                    searchResults.size == 1 -> t("1 match", "1 coincidencia")
                                    else -> t("${searchResults.size} matches", "${searchResults.size} coincidencias")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Ink.Muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(searchResults) { idx, match ->
                                    val selected = idx == activeSearchIdx
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) Ink.Raised else Ink.Surface)
                                            .clickable {
                                                activeSearchIdx = idx
                                                jumpToPage(match.page, recordReturn = true)
                                            }
                                            .padding(10.dp),
                                    ) {
                                        Text(t("Page ${match.page + 1}", "Página ${match.page + 1}"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                        Spacer(Modifier.height(2.dp))
                                        Text(match.snippet, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        ReaderLeftTab.DISPLAY -> {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(t("Reading mode", "Modo de lectura"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                ReaderModeSegmentedGrid(
                                    selected = mode,
                                    onSelect = { m ->
                                        mode = m
                                        onUpdatePreferences { it.copy(mode = m) }
                                    },
                                )

                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                Text(t("Page appearance", "Aspecto de página"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                ReaderPageThemeTray(
                                    selected = pageTheme,
                                    onSelect = { pt ->
                                        pageTheme = pt
                                        onUpdatePreferences { it.copy(pageTheme = pt) }
                                    },
                                )

                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                Text(t("Progress bar position", "Posición de la barra de progreso"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                ReaderProgressBarPositionPicker(
                                    selected = progressBarPosition,
                                    onSelect = { pos ->
                                        progressBarPosition = pos
                                        onUpdatePreferences { it.copy(readerProgressBarPosition = pos) }
                                    },
                                )

                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                        Text("${(dimming * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    ReaderSlimSlider(
                                        value = dimming,
                                        valueRange = 0f..0.65f,
                                        onValueChange = {
                                            dimming = it
                                            onUpdatePreferences { p -> p.copy(pdfDimming = it) }
                                        },
                                    )
                                }

                                ReaderFlatSwitchRow(
                                    title = t("Crop white margins", "Recortar márgenes blancos"),
                                    checked = cropMargins,
                                    onCheckedChange = {
                                        cropMargins = it
                                        onUpdatePreferences { p -> p.copy(cropMargins = it) }
                                    },
                                )
                                ReaderFlatSwitchRow(
                                    title = t("RTL double-page spreads", "Páginas dobles D→I"),
                                    checked = doublePageRtl,
                                    onCheckedChange = {
                                        doublePageRtl = it
                                        onUpdatePreferences { p -> p.copy(pdfDoublePageRtl = it) }
                                    },
                                )
                                ReaderFlatSwitchRow(
                                    title = t("Always-on Mini-HUD", "Mini-HUD siempre visible"),
                                    checked = miniHud,
                                    onCheckedChange = {
                                        miniHud = it
                                        onUpdatePreferences { p -> p.copy(readerMiniHud = it) }
                                    },
                                )

                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                DesktopActionRow(
                                    label = t("Jump to page…", "Ir a la página…"),
                                    icon = Symbols.Forward,
                                    onClick = { showJumpDialog = true },
                                )
                            }
                        }
                    }
                }
            }
            ResizablePanelDivider(
                currentWidthDp = leftPanelWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_READER_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_READER_PANEL_DP.toFloat(),
                dragDirection = 1f,
                onWidthPreview = { leftPanelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(readerPanelWidthDp = committed) } },
            )
        }

        // =====================================================================
        // Main Reading Canvas
        // =====================================================================
        val hasSelection = !selectedText.isNullOrBlank() || selectedBounds != null
        val clearSelection: () -> Unit = {
            selectedText = null
            selectedBounds = null
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { wide = it.width > it.height }
                .background(backdrop)
                .pointerInput(Unit) {
                    detectTapGestures {
                        if (selectedText != null || selectedBounds != null) {
                            selectedText = null
                            selectedBounds = null
                        }
                    }
                },
        ) {
            when {
                loadError != null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(t("Could not open PDF", "No se ha podido abrir el PDF"), style = MaterialTheme.typography.titleLarge, color = Ink.Error)
                        Spacer(Modifier.height(8.dp))
                        Text(loadError!!, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onClose) { Text(t("Back to Library", "Volver a la biblioteca")) }
                    }
                }
                eng == null -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = Ink.Accent)
                }
                mode == ReadingMode.CONTINUOUS -> {
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)
                    val contHScroll = rememberScrollState()
                    var contViewportSize by remember { mutableStateOf(IntSize.Zero) }
                    var contContentWidth by remember { mutableStateOf(0) }
                    var pendingContZoom by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) } // (itemIdx, targetItemOffset, targetScrollX)
                    var pendingContPrevW by remember { mutableStateOf(0) }

                    LaunchedEffect(currentPage) {
                        if (listState.firstVisibleItemIndex != currentPage && pendingContZoom == null) {
                            listState.scrollToItem(currentPage)
                        }
                    }
                    LaunchedEffect(listState.firstVisibleItemIndex) {
                        if (listState.firstVisibleItemIndex in 0 until eng.pageCount && pendingContZoom == null) {
                            currentPage = listState.firstVisibleItemIndex
                        }
                    }
                    LaunchedEffect(pendingContZoom) {
                        val (itemIdx, targetOffset, targetX) = pendingContZoom ?: return@LaunchedEffect
                        if (contContentWidth == pendingContPrevW) {
                            withTimeoutOrNull(120L) {
                                snapshotFlow { contContentWidth }.first { it != pendingContPrevW }
                            }
                        }
                        contHScroll.scrollTo(targetX.coerceIn(0, contHScroll.maxValue))
                        if (targetOffset >= 0) {
                            listState.scrollToItem(itemIdx, targetOffset)
                        } else {
                            listState.scrollToItem(itemIdx, 0)
                            listState.scrollBy(targetOffset.toFloat())
                        }
                        pendingContZoom = null
                    }

                    val contTopPad = if (progressBarPosition == ReaderProgressBarPosition.TOP) 72.dp else 24.dp
                    val contBotPad = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 76.dp else 24.dp
                    val contStartPad = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 68.dp else 36.dp
                    val contEndPad = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 68.dp else 36.dp
                    val density = LocalDensity.current

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { contViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = zoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.5f, 4.0f)
                                if (abs(newZoom - oldZoom) > 0.001f) {
                                    val ratio = newZoom / oldZoom
                                    val vpW = contViewportSize.width.toFloat().coerceAtLeast(1f)
                                    val oldPagePx = with(density) { (820f * oldZoom).dp.toPx() }
                                    val startPadPx = with(density) { contStartPad.toPx() }
                                    val endPadPx = with(density) { contEndPad.toPx() }
                                    val mouseX = change.position.x
                                    val mouseY = change.position.y
                                    val targetX = computeCenteredColumnZoomScroll(
                                        currentScrollPx = contHScroll.value,
                                        cursorPx = mouseX,
                                        viewportPx = vpW,
                                        oldPagePx = oldPagePx,
                                        startPadPx = startPadPx,
                                        endPadPx = endPadPx,
                                        ratio = ratio,
                                    )
                                    val layoutInfo = listState.layoutInfo
                                    val vpStart = layoutInfo.viewportStartOffset.toFloat()
                                    val hitItem = layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                        val top = item.offset + vpStart
                                        mouseY >= top && mouseY <= top + item.size
                                    } ?: layoutInfo.visibleItemsInfo.minByOrNull { item ->
                                        abs((item.offset + vpStart + item.size * 0.5f) - mouseY)
                                    }
                                    if (hitItem != null) {
                                        val relY = mouseY - (hitItem.offset + vpStart)
                                        val targetOffset = (relY * ratio - (mouseY - vpStart)).roundToInt()
                                        pendingContPrevW = contContentWidth
                                        pendingContZoom = Triple(hitItem.index, targetOffset, targetX)
                                    }
                                    zoom = newZoom
                                }
                                change.consume()
                            },
                    ) {
                        val pageWidthDp = (820f * zoom).dp
                        val columnWidthDp = maxOf(maxWidth, pageWidthDp + contStartPad + contEndPad)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .horizontalScroll(contHScroll),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .width(columnWidthDp)
                                    .fillMaxHeight()
                                    .onSizeChanged { contContentWidth = it.width }
                                    .padding(start = contStartPad, end = contEndPad),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                contentPadding = PaddingValues(top = contTopPad, bottom = contBotPad),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                items(eng.pageCount) { p ->
                                    PdfPageSurface(
                                        engine = eng,
                                        pageIndex = p,
                                        pageTheme = pageTheme,
                                        cropMargins = cropMargins,
                                        maxWidthDp = pageWidthDp,
                                        onWidthMeasured = { w -> if (w > 0) lastPageWidthPx = w },
                                        hasSelection = hasSelection,
                                        onClearSelection = clearSelection,
                                        searchMatches = searchResults.filter { it.page == p },
                                        activeMatch = searchResults.getOrNull(activeSearchIdx)?.takeIf { it.page == p },
                                        selectedRects = selectedBounds?.takeIf { it.first == p }?.second.orEmpty(),
                                        onTextSelected = { text, rects ->
                                            selectedText = text
                                            selectedBounds = if (text.isBlank()) null else p to rects
                                        },
                                        onLinkClicked = { link ->
                                            clearSelection()
                                            when (val t = link.target) {
                                                is PdfLinkTarget.InternalPage -> jumpToPage(t.page, recordReturn = true)
                                                is PdfLinkTarget.ExternalUri -> WindowsPlatform.openExternalUri(t.uri)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    val spread = spreads.getOrNull(currentSlot) ?: DoublePageSpread(listOf(currentPage))
                    val orderedPages = if (spread.pageIndices.size == 2 && isRtlMode) {
                        spread.pageIndices.asReversed()
                    } else {
                        spread.pageIndices
                    }
                    val pagedHScroll = rememberScrollState()
                    val pagedVScroll = rememberScrollState()
                    var pagedViewportSize by remember { mutableStateOf(IntSize.Zero) }
                    var pagedContentSize by remember { mutableStateOf(IntSize.Zero) }
                    var pendingZoomScroll by remember { mutableStateOf<Triple<Int, Int, IntSize>?>(null) }

                    LaunchedEffect(currentSlot) {
                        pagedHScroll.scrollTo(0)
                        pagedVScroll.scrollTo(0)
                    }

                    LaunchedEffect(pendingZoomScroll) {
                        val (tx, ty, prevSize) = pendingZoomScroll ?: return@LaunchedEffect
                        if (pagedContentSize == prevSize) {
                            withTimeoutOrNull(120L) {
                                snapshotFlow { pagedContentSize }.first { it != prevSize }
                            }
                        }
                        pagedHScroll.scrollTo(tx.coerceIn(0, pagedHScroll.maxValue))
                        pagedVScroll.scrollTo(ty.coerceIn(0, pagedVScroll.maxValue))
                        pendingZoomScroll = null
                    }

                    val pagedTopPad = if (progressBarPosition == ReaderProgressBarPosition.TOP) 74.dp else 22.dp
                    val pagedBotPad = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 76.dp else 22.dp
                    val pagedStartPad = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 68.dp else 32.dp
                    val pagedEndPad = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 68.dp else 32.dp
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = pagedStartPad, end = pagedEndPad, top = pagedTopPad, bottom = pagedBotPad)
                            .onSizeChanged { pagedViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = zoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.5f, 4.0f)
                                if (abs(newZoom - oldZoom) > 0.001f) {
                                    val ratio = newZoom / oldZoom
                                    val targetX = computeCursorZoomScroll(
                                        currentScrollPx = pagedHScroll.value,
                                        cursorPx = change.position.x,
                                        viewportPx = pagedViewportSize.width.toFloat(),
                                        oldContentPx = pagedContentSize.width.toFloat(),
                                        ratio = ratio,
                                    )
                                    val targetY = computeCursorZoomScroll(
                                        currentScrollPx = pagedVScroll.value,
                                        cursorPx = change.position.y,
                                        viewportPx = pagedViewportSize.height.toFloat(),
                                        oldContentPx = pagedContentSize.height.toFloat(),
                                        ratio = ratio,
                                    )
                                    pendingZoomScroll = Triple(targetX, targetY, pagedContentSize)
                                    zoom = newZoom
                                }
                                change.consume()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val availW = maxWidth
                        val availH = maxHeight.coerceAtLeast(240.dp)
                        Box(
                            modifier = Modifier
                                .horizontalScroll(pagedHScroll)
                                .verticalScroll(pagedVScroll),
                        ) {
                            Row(
                                modifier = Modifier.onSizeChanged { pagedContentSize = it },
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                for (p in orderedPages) {
                                    val size = eng.effectivePageSize(p, cropMargins)
                                    val aspect = size.width / size.height.coerceAtLeast(1f)
                                    val perPageMaxW = if (orderedPages.size == 2) (availW - 10.dp) / 2f else availW
                                    val fitH = min(availH.value, perPageMaxW.value / aspect) * zoom
                                    val fitW = fitH * aspect
                                    PdfPageSurface(
                                        engine = eng,
                                        pageIndex = p,
                                        pageTheme = pageTheme,
                                        cropMargins = cropMargins,
                                        maxWidthDp = fitW.dp,
                                        onWidthMeasured = { w -> if (w > 0) lastPageWidthPx = w },
                                        onEdgeClick = if (preferences.pdfTapZones) { right -> stepPage(if (right != isRtlMode) 1 else -1) } else null,
                                        hasSelection = hasSelection,
                                        onClearSelection = clearSelection,
                                        searchMatches = searchResults.filter { it.page == p },
                                        activeMatch = searchResults.getOrNull(activeSearchIdx)?.takeIf { it.page == p },
                                        selectedRects = selectedBounds?.takeIf { it.first == p }?.second.orEmpty(),
                                        onTextSelected = { text, rects ->
                                            selectedText = text
                                            selectedBounds = if (text.isBlank()) null else p to rects
                                        },
                                        onLinkClicked = { link ->
                                            clearSelection()
                                            when (val t = link.target) {
                                                is PdfLinkTarget.InternalPage -> jumpToPage(t.page, recordReturn = true)
                                                is PdfLinkTarget.ExternalUri -> WindowsPlatform.openExternalUri(t.uri)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Brightness dimming overlay
            if (dimming > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dimming)),
                )
            }

            // Return pill after following a TOC / Link jump
            if (returnPage != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Ink.Surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, Ink.Line),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .clickable {
                            val target = returnPage!!
                            returnPage = null
                            jumpToPage(target)
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Symbols.Back, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Return to p. ${returnPage!! + 1}", "Volver a la pág. ${returnPage!! + 1}"), style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                    }
                }
            }

            // Selected text copy pill
            if (!selectedText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Ink.Surface,
                    border = BorderStroke(1.dp, Ink.Accent.copy(alpha = 0.5f)),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            selectedText!!.take(48) + if (selectedText!!.length > 48) "…" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Text,
                        )
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(selectedText!!))
                                toastMessage = tr("Copied to clipboard", "Copiado al portapapeles")
                                selectedText = null
                                selectedBounds = null
                            },
                        ) {
                            Icon(Symbols.Copy, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("Copy", "Copiar"))
                        }
                    }
                }
            }

            // Sleek, fixed-width customizable reading progress bar (no next/prev arrows; title never resizes track)
            DesktopReaderProgressBar(
                position = progressBarPosition,
                currentPage = currentPage,
                pageCount = pageCount,
                title = activeTocTitle ?: book.title,
                rtl = isRtlMode,
                onScrubToPage = { target -> jumpToPage(target) },
                onPageCounterClick = { showJumpDialog = true },
            )

            // Optional Always-On Mini-HUD (top-left of canvas)
            if (miniHud && pageCount > 0) {
                val timeStr = remember(currentPage) { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
                val battery = remember { WindowsPlatform.getBatteryPercent() }
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(14.dp),
                ) {
                    val label = buildString {
                        append("${currentPage + 1}/$pageCount")
                        append("  ·  ")
                        append(timeStr)
                        if (battery != null) append("  ·  $battery%")
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFEAECE6),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            if (toastMessage != null) {
                Surface(
                    color = Ink.Raised,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Ink.Line),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                ) {
                    Text(
                        toastMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Text,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (showJumpDialog && pageCount > 0) {
        var input by remember { mutableStateOf("${currentPage + 1}") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text(t("Jump to page", "Ir a la página")) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    label = { Text(t("Page (1–$pageCount)", "Página (1–$pageCount)")) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        input.toIntOrNull()?.let { jumpToPage(it - 1, recordReturn = true) }
                        showJumpDialog = false
                    },
                ) { Text(t("Go", "Ir")) }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) { Text(t("Cancel", "Cancelar")) }
            },
        )
    }
}

@Composable
private fun PdfPageSurface(
    engine: DesktopPdfEngine,
    pageIndex: Int,
    pageTheme: PageTheme,
    cropMargins: Boolean,
    maxWidthDp: androidx.compose.ui.unit.Dp,
    onWidthMeasured: ((Int) -> Unit)? = null,
    onEdgeClick: ((Boolean) -> Unit)? = null,
    hasSelection: Boolean = false,
    onClearSelection: () -> Unit = {},
    searchMatches: List<PdfSearchMatch>,
    activeMatch: PdfSearchMatch?,
    selectedRects: List<NormalizedRect>,
    onTextSelected: (String, List<NormalizedRect>) -> Unit,
    onLinkClicked: (PdfLink) -> Unit,
) {
    // Consecutive pages can reuse a layout node without another size change.
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val targetWidthPx = boxSize.width
    val pageSize = engine.effectivePageSize(pageIndex, cropMargins)
    val aspect = pageSize.width / pageSize.height.coerceAtLeast(1f)
    val crop = if (cropMargins) engine.cropFor(pageIndex) else PageCrop()
    val edgeClick by rememberUpdatedState(onEdgeClick)
    val latestHasSelection by rememberUpdatedState(hasSelection)
    val latestClearSelection by rememberUpdatedState(onClearSelection)
    val useLcdText = pageTheme == PageTheme.ORIGINAL || pageTheme == PageTheme.SEPIA
    var bitmap by remember(engine, pageIndex, cropMargins) {
        mutableStateOf(
            if (targetWidthPx > 0) engine.getCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText) else null,
        )
    }
    var isPreviewBitmap by remember(engine, pageIndex, cropMargins) { mutableStateOf(false) }
    var renderError by remember(engine, pageIndex, targetWidthPx, cropMargins) { mutableStateOf<String?>(null) }
    var retryTick by remember(engine, pageIndex) { mutableStateOf(0) }
    var links by remember(engine, pageIndex) { mutableStateOf<List<PdfLink>>(emptyList()) }
    var words by remember(engine, pageIndex) { mutableStateOf<List<PdfWord>>(emptyList()) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(engine, pageIndex, targetWidthPx, cropMargins, useLcdText, retryTick) {
        if (targetWidthPx <= 0) return@LaunchedEffect
        renderError = null
        val exactCached = engine.hasExactCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText)
        if (exactCached) {
            bitmap = engine.getCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText)
            isPreviewBitmap = false
        } else {
            // Only debounce when scaling an already-sharp bitmap (e.g. live Ctrl+Scroll zooming).
            // With native PDFium (~10 ms/page), skip low-res preview flash when PDFium is active.
            if (bitmap != null && !isPreviewBitmap) {
                delay(if (engine.usingNativePdfium) 45L else 90L)
            } else if (bitmap == null && !engine.usingNativePdfium) {
                val previewDpi = engine.previewDpi(pageIndex, cropMargins)
                runCatching {
                    engine.renderPage(pageIndex, targetDpi = previewDpi, cropEnabled = cropMargins)
                }.onSuccess { preview ->
                    bitmap = preview
                    isPreviewBitmap = true
                }
            }
            runCatching {
                engine.renderPageForDisplay(
                    pageIndex,
                    targetWidthPx = targetWidthPx,
                    cropEnabled = cropMargins,
                    lcdText = useLcdText,
                )
            }.onSuccess { rendered ->
                bitmap = rendered
                isPreviewBitmap = false
            }.onFailure { err ->
                if (bitmap == null) {
                    renderError = err.message ?: err::class.java.simpleName
                }
            }
        }
        runCatching {
            engine.extractPageLinks(pageIndex)
        }.onSuccess { extracted ->
            links = extracted
        }
    }

    val colorFilter = remember(pageTheme) { DesktopPageThemeFilter.colorFilter(pageTheme) }
    val accent = Ink.Accent
    val warm = Ink.Warm
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .width(maxWidthDp)
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(3.dp))
            .background(DesktopPageThemeFilter.pageFillColor(pageTheme))
            .onSizeChanged {
                boxSize = it
                if (it.width > 0) onWidthMeasured?.invoke(it.width)
            }
            .pointerInput(links, boxSize, crop) {
                detectTapGestures { offset ->
                    if (boxSize.width <= 0 || boxSize.height <= 0) return@detectTapGestures
                    val x = offset.x / boxSize.width
                    val nx = crop.left + x * crop.widthFraction
                    val ny = crop.top + offset.y / boxSize.height * crop.heightFraction
                    val hit = links.firstOrNull {
                        nx in it.bounds.left..it.bounds.right && ny in it.bounds.top..it.bounds.bottom
                    }
                    when {
                        hit != null -> {
                            latestClearSelection()
                            onLinkClicked(hit)
                        }
                        latestHasSelection -> latestClearSelection()
                        x < 0.2f || x > 0.8f -> edgeClick?.invoke(x > 0.8f)
                    }
                }
            }
            .pointerInput(engine, pageIndex, boxSize, crop) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (latestHasSelection) latestClearSelection()
                        dragStart = start
                        if (words.isEmpty()) {
                            scope.launch { words = engine.extractPageWords(pageIndex) }
                        }
                    },
                    onDrag = { change, _ ->
                        val s = dragStart ?: return@detectDragGestures
                        if (boxSize.width <= 0 || boxSize.height <= 0 || words.isEmpty()) return@detectDragGestures
                        val l = crop.left + min(s.x, change.position.x) / boxSize.width * crop.widthFraction
                        val r = crop.left + max(s.x, change.position.x) / boxSize.width * crop.widthFraction
                        val t = crop.top + min(s.y, change.position.y) / boxSize.height * crop.heightFraction
                        val b = crop.top + max(s.y, change.position.y) / boxSize.height * crop.heightFraction
                        val picked = words.filter { w ->
                            w.bounds.right >= l && w.bounds.left <= r && w.bounds.bottom >= t && w.bounds.top <= b
                        }
                        if (picked.isNotEmpty()) {
                            onTextSelected(picked.joinToString(" ") { it.text }, picked.map { it.bounds })
                        }
                    },
                    onDragEnd = { dragStart = null },
                )
            },
    ) {
        val img = bitmap
        if (img != null) {
            val isPixelExact = boxSize.width > 0 && abs(img.width - boxSize.width) <= 2 && abs(img.height - boxSize.height) <= 2
            Image(
                bitmap = img,
                contentDescription = t("Page ${pageIndex + 1}", "Página ${pageIndex + 1}"),
                contentScale = ContentScale.FillBounds,
                filterQuality = if (isPixelExact) FilterQuality.None else FilterQuality.Low,
                colorFilter = colorFilter,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (renderError != null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = t("Could not render page ${pageIndex + 1}", "No se pudo renderizar la página ${pageIndex + 1}"),
                    style = MaterialTheme.typography.titleSmall,
                    color = Ink.Error,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = renderError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { retryTick++ }) {
                    Text(t("Retry", "Reintentar"))
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Muted, modifier = Modifier.size(24.dp))
            }
        }

        // Highlights overlay (search matches & selection)
        if (searchMatches.isNotEmpty() || selectedRects.isNotEmpty()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                for (m in searchMatches) {
                    val isActive = m == activeMatch
                    val fill = if (isActive) warm.copy(alpha = 0.42f) else accent.copy(alpha = 0.28f)
                    for (bounds in m.bounds) {
                        val r = crop.project(bounds)
                        drawRect(
                            color = fill,
                            topLeft = Offset(r.left * size.width, r.top * size.height),
                            size = Size(r.width * size.width, r.height * size.height),
                        )
                        if (isActive) {
                            drawRect(
                                color = warm,
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 1.5f),
                            )
                        }
                    }
                }
                for (bounds in selectedRects) {
                    val r = crop.project(bounds)
                    drawRect(
                        color = accent.copy(alpha = 0.35f),
                        topLeft = Offset(r.left * size.width, r.top * size.height),
                        size = Size(r.width * size.width, r.height * size.height),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReaderRailIconButton(
    icon: ImageVector,
    tooltip: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Ink.Raised else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = tooltip,
            tint = if (active) Ink.Accent else Ink.Muted,
            modifier = Modifier.size(19.dp),
        )
    }
}
