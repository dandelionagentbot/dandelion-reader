package app.dandelion.reader.reader

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.epub.*
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.ResizablePanelDivider
import app.dandelion.reader.ui.StaticPanelDivider
import app.dandelion.reader.ui.Symbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Desktop
import java.io.File
import java.net.URI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foliate-inspired Desktop EPUB Reader with:
 * - Single-column paginated, 2-column book spread (double page), and continuous scrolled modes
 * - Exact Compose TextMeasurer line-boundary pagination (never clips lines)
 * - Customizable typography (Serif/Sans/Mono, size, line spacing, margins, justification)
 * - 4 themes (Original, Sepia, Dark, Night), dimming, mini-HUD, and repositionable progress bar
 * - Docked resizable sidebar: hierarchical TOC, Bookmarks, Full-book Search, Appearance settings
 * - Footnote/endnote popovers, internal link return-anchor, native text selection, keyboard/wheel nav
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopEpubReader(
    book: BookEntity,
    epubFile: File,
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
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val focusRequester = remember { FocusRequester() }

    var epubBook by remember(epubFile) { mutableStateOf<EpubBook?>(null) }
    var loadError by remember(epubFile) { mutableStateOf<String?>(null) }
    var currentSection by remember(epubFile) { mutableStateOf<EpubSection?>(null) }
    var bookmarks by remember(book.id) { mutableStateOf(db?.queryBookmarks(book.id).orEmpty()) }

    var mode by remember { mutableStateOf(initialProgress?.mode ?: preferences.mode) }
    var pageTheme by remember { mutableStateOf(preferences.pageTheme) }
    var dimming by remember { mutableStateOf(preferences.pdfDimming) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var progressBarPosition by remember { mutableStateOf(preferences.readerProgressBarPosition) }

    var typography by remember {
        mutableStateOf(
            EpubTypography(
                fontFamily = EpubFontFamily.fromStored(preferences.epubFontFamily),
                fontSizeSp = preferences.epubFontSizeSp,
                lineHeightMultiplier = preferences.epubLineHeight,
                marginLevel = preferences.epubMargins,
                justify = preferences.epubJustify,
            ),
        )
    }

    var sectionIndex by remember { mutableStateOf((initialProgress?.page ?: 0).coerceAtLeast(0)) }
    var targetSectionFraction by remember { mutableStateOf((initialProgress?.offset ?: 0f).coerceIn(0f, 1f)) }
    var pendingAnchorId by remember { mutableStateOf<String?>(null) }
    var pendingBlockIndex by remember { mutableStateOf<Int?>(null) }
    var pendingStartAtEnd by remember { mutableStateOf(false) }
    var pageInSection by remember { mutableStateOf(0) }

    var leftPanelOpen by remember { mutableStateOf(initialLeftPanelOpen ?: preferences.readerLeftPanelOpen) }
    var leftTab by remember { mutableStateOf(initialLeftPanelTab ?: ReaderLeftTab.TOC) }
    var returnPosition by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    var activeFootnote by remember { mutableStateOf<EpubFootnote?>(null) }
    var toastMessage by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf(initialSearchQuery) }
    var searchResults by remember { mutableStateOf<List<EpubSearchMatch>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var activeSearchIdx by remember { mutableStateOf(-1) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val sessionStartMs = remember(book.id) { System.currentTimeMillis() }
    val sessionStartSection = remember(book.id) { sectionIndex }
    val visitedSections = remember(book.id) { mutableSetOf(sectionIndex) }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val wide = with(density) { viewportSize.width.toDp() >= 920.dp }
    val isRtl = mode == ReadingMode.BOOK_RTL || (epubBook?.rtl == true && mode != ReadingMode.BOOK)
    val paired = mode.isDoublePage || (mode.isPaged && preferences.pdfDoublePageAutoWide && wide)
    val palette = remember(pageTheme) { EpubThemeColors.palette(pageTheme) }

    val imageCache = remember(epubFile) { HashMap<String, ImageBitmap>() }
    val continuousListState = rememberLazyListState()

    fun updateTypography(transform: (EpubTypography) -> EpubTypography) {
        val next = transform(typography)
        typography = next
        onUpdatePreferences {
            it.copy(
                epubFontFamily = next.fontFamily.name,
                epubFontSizeSp = next.clampedFontSizeSp,
                epubLineHeight = next.clampedLineHeight,
                epubMargins = next.clampedMarginLevel,
                epubJustify = next.justify,
            )
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    LaunchedEffect(epubFile) {
        loadError = null
        runCatching {
            withContext(Dispatchers.IO) { EpubBook.open(epubFile) }
        }.onSuccess { opened ->
            epubBook = opened
            sectionIndex = sectionIndex.coerceIn(0, (opened.sectionCount - 1).coerceAtLeast(0))
            if (initialSearchQuery.isNotBlank()) {
                searching = true
                searchResults = withContext(Dispatchers.IO) { opened.search(initialSearchQuery) }
                activeSearchIdx = if (searchResults.isNotEmpty()) 0 else -1
                searching = false
            }
        }.onFailure { err ->
            loadError = err.message ?: tr("Unable to open EPUB.", "No se puede abrir el EPUB.")
        }
    }

    LaunchedEffect(epubBook, sectionIndex) {
        val loaded = epubBook ?: return@LaunchedEffect
        visitedSections += sectionIndex
        val sec = withContext(Dispatchers.IO) { runCatching { loaded.section(sectionIndex) }.getOrNull() }
        currentSection = sec
        if (mode == ReadingMode.CONTINUOUS && sec != null) {
            val targetIdx = when {
                pendingAnchorId != null -> sec.anchors[pendingAnchorId] ?: 0
                pendingBlockIndex != null -> pendingBlockIndex!!.coerceIn(0, (sec.blocks.size - 1).coerceAtLeast(0))
                pendingStartAtEnd -> (sec.blocks.size - 1).coerceAtLeast(0)
                targetSectionFraction > 0f && sec.blocks.isNotEmpty() ->
                    (targetSectionFraction * (sec.blocks.size - 1)).roundToInt().coerceIn(0, sec.blocks.lastIndex)
                else -> 0
            }
            pendingAnchorId = null
            pendingBlockIndex = null
            pendingStartAtEnd = false
            continuousListState.scrollToItem(targetIdx)
        }
    }

    LaunchedEffect(preferences.keepAwake) {
        WindowsPlatform.setKeepAwake(preferences.keepAwake)
    }

    // Measure the actual live content area inside a page column so pagination matches rendered height 1:1.
    var measuredColumnSize by remember { mutableStateOf(IntSize.Zero) }
    val marginHorizontalDp = when (typography.clampedMarginLevel) {
        0 -> 28.dp
        2 -> 72.dp
        else -> 48.dp
    }
    val topInset = if (progressBarPosition == ReaderProgressBarPosition.TOP) 72.dp else 18.dp
    val bottomInset = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 76.dp else 18.dp
    val startInset = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 60.dp else 18.dp
    val endInset = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 60.dp else 18.dp

    val columnDimsPx = remember(measuredColumnSize, viewportSize, paired, marginHorizontalDp, topInset, bottomInset, startInset, endInset, density) {
        if (measuredColumnSize.width >= 120 && measuredColumnSize.height >= 120) {
            measuredColumnSize.width to measuredColumnSize.height
        } else if (viewportSize.width <= 0 || viewportSize.height <= 0) {
            0 to 0
        } else {
            val availW = (viewportSize.width - with(density) { (startInset + endInset).roundToPx() }).coerceAtLeast(240)
            val availH = (viewportSize.height - with(density) { (topInset + bottomInset).roundToPx() }).coerceAtLeast(240)
            val maxSheetW = if (paired) {
                min(availW, with(density) { 1280.dp.roundToPx() })
            } else {
                min(availW, with(density) { 780.dp.roundToPx() })
            }
            val padX = with(density) { marginHorizontalDp.roundToPx() }
            val spineW = if (paired) with(density) { 14.dp.roundToPx() } else 0
            val padY = with(density) { 104.dp.roundToPx() } // 36dp outer vertical pad + running header + running footer
            val colW = if (paired) {
                ((maxSheetW - spineW) / 2 - padX * 2).coerceAtLeast(180)
            } else {
                (maxSheetW - padX * 2).coerceAtLeast(200)
            }
            val colH = (availH - padY).coerceAtLeast(180)
            colW to colH
        }
    }

    val pages = remember(currentSection, columnDimsPx, typography, palette) {
        val sec = currentSection
        if (sec == null || columnDimsPx.first <= 0 || columnDimsPx.second <= 0) {
            emptyList()
        } else {
            EpubPaginator.paginate(
                section = sec,
                textMeasurer = textMeasurer,
                density = density,
                columnWidthPx = columnDimsPx.first,
                columnHeightPx = columnDimsPx.second,
                typography = typography,
                palette = palette,
            )
        }
    }

    // Reconcile pageInSection whenever chapter or layout changes
    LaunchedEffect(currentSection, pages) {
        val sec = currentSection ?: return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect
        val resolved = when {
            pendingStartAtEnd -> {
                pendingStartAtEnd = false
                if (paired && pages.size >= 2) ((pages.lastIndex) / 2) * 2 else pages.lastIndex
            }
            pendingAnchorId != null -> {
                val bIdx = sec.anchors[pendingAnchorId] ?: 0
                pendingAnchorId = null
                EpubPaginator.pageIndexForBlock(pages, bIdx)
            }
            pendingBlockIndex != null -> {
                val bIdx = pendingBlockIndex!!
                pendingBlockIndex = null
                EpubPaginator.pageIndexForBlock(pages, bIdx)
            }
            else -> EpubPaginator.pageIndexForFraction(pages, targetSectionFraction)
        }
        pageInSection = if (paired) (resolved / 2) * 2 else resolved.coerceIn(0, pages.lastIndex)
    }

    val currentSectionFraction = remember(mode, pages, pageInSection, continuousListState.firstVisibleItemIndex, currentSection) {
        if (mode == ReadingMode.CONTINUOUS) {
            val totalBlocks = (currentSection?.blocks?.size ?: 1).coerceAtLeast(1)
            if (totalBlocks <= 1) 0f
            else (continuousListState.firstVisibleItemIndex.toFloat() / (totalBlocks - 1)).coerceIn(0f, 1f)
        } else {
            EpubPaginator.fractionForPage(pages, pageInSection)
        }
    }

    // Keep targetSectionFraction synced when user pages/scrolls so font/window resize preserves position!
    LaunchedEffect(currentSectionFraction) {
        targetSectionFraction = currentSectionFraction
    }

    // Persist progress periodically and on close
    fun saveCurrentProgress() {
        val loaded = epubBook ?: return
        val now = System.currentTimeMillis()
        val overall = loaded.overallProgress(sectionIndex, currentSectionFraction)
        onSaveProgress(
            ReadingProgress(
                bookId = book.id,
                page = sectionIndex.coerceIn(0, (loaded.sectionCount - 1).coerceAtLeast(0)),
                pageCount = loaded.sectionCount,
                offset = currentSectionFraction,
                mode = mode,
                started = true,
                finished = overall >= 0.985f || (sectionIndex >= loaded.sectionCount - 1 && currentSectionFraction >= 0.9f),
                lastRead = now,
            ),
        )
    }

    DisposableEffect(book.id, epubFile) {
        onDispose {
            WindowsPlatform.setKeepAwake(false)
            saveCurrentProgress()
            val durationMs = System.currentTimeMillis() - sessionStartMs
            if (durationMs >= 5_000L) {
                onRecordSession(
                    ReadingSessionEntity(
                        bookId = book.id,
                        bookTitle = book.title,
                        startedAt = sessionStartMs,
                        endedAt = System.currentTimeMillis(),
                        durationMs = durationMs,
                        pagesRead = visitedSections.size.coerceAtLeast(1),
                        startPage = sessionStartSection,
                        endPage = sectionIndex,
                        dayKey = localDayKey(System.currentTimeMillis()),
                    ),
                )
            }
            epubBook?.close()
        }
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2200L)
            toastMessage = null
        }
    }

    fun jumpToTarget(targetSection: Int, fraction: Float = 0f, anchor: String? = null, blockIdx: Int? = null, recordReturn: Boolean = false) {
        val loaded = epubBook ?: return
        val clamped = targetSection.coerceIn(0, loaded.sectionCount - 1)
        if (recordReturn && (clamped != sectionIndex || abs(fraction - currentSectionFraction) > 0.08f)) {
            returnPosition = sectionIndex to currentSectionFraction
        }
        pendingAnchorId = anchor?.takeIf { it.isNotBlank() }
        pendingBlockIndex = blockIdx
        pendingStartAtEnd = false
        targetSectionFraction = fraction.coerceIn(0f, 1f)
        if (clamped == sectionIndex) {
            val sec = currentSection
            if (sec != null && mode != ReadingMode.CONTINUOUS && pages.isNotEmpty()) {
                val targetPage = when {
                    anchor != null && anchor.isNotBlank() -> EpubPaginator.pageIndexForBlock(pages, sec.anchors[anchor] ?: 0)
                    blockIdx != null -> EpubPaginator.pageIndexForBlock(pages, blockIdx)
                    else -> EpubPaginator.pageIndexForFraction(pages, fraction)
                }
                pageInSection = if (paired) (targetPage / 2) * 2 else targetPage
                pendingAnchorId = null
                pendingBlockIndex = null
            } else if (sec != null && mode == ReadingMode.CONTINUOUS) {
                val targetItem = when {
                    anchor != null && anchor.isNotBlank() -> sec.anchors[anchor] ?: 0
                    blockIdx != null -> blockIdx.coerceIn(0, (sec.blocks.size - 1).coerceAtLeast(0))
                    else -> (fraction * (sec.blocks.size - 1).coerceAtLeast(0)).roundToInt()
                }
                scope.launch { continuousListState.scrollToItem(targetItem) }
                pendingAnchorId = null
                pendingBlockIndex = null
            }
        } else {
            sectionIndex = clamped
        }
    }

    fun stepPage(delta: Int) {
        val loaded = epubBook ?: return
        if (mode == ReadingMode.CONTINUOUS) {
            val nextSec = (sectionIndex + delta).coerceIn(0, loaded.sectionCount - 1)
            if (nextSec != sectionIndex) {
                jumpToTarget(nextSec, fraction = 0f)
            }
            return
        }
        val step = if (paired) 2 else 1
        val next = pageInSection + delta * step
        when {
            next in pages.indices -> pageInSection = if (paired) (next / 2) * 2 else next
            delta > 0 && sectionIndex < loaded.sectionCount - 1 -> {
                pendingStartAtEnd = false
                targetSectionFraction = 0f
                sectionIndex += 1
            }
            delta < 0 && sectionIndex > 0 -> {
                pendingStartAtEnd = true
                targetSectionFraction = 1f
                sectionIndex -= 1
            }
        }
    }

    fun handleLinkClick(href: String, isFootnoteRef: Boolean, label: String) {
        val loaded = epubBook ?: return
        if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            runCatching {
                if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(href))
            }
            return
        }
        if (isFootnoteRef) {
            val note = loaded.resolveFootnote(href, label)
            if (note != null) {
                activeFootnote = note
                return
            }
        }
        val target = loaded.target(href)
        if (target != null) {
            jumpToTarget(target.section, anchor = target.fragment, recordReturn = true)
        }
    }

    fun toggleBookmark() {
        val database = db ?: return
        val loaded = epubBook ?: return
        val existing = bookmarks.firstOrNull { it.page == sectionIndex }
        if (existing != null) {
            database.deleteBookmark(book.id, sectionIndex)
            bookmarks = database.queryBookmarks(book.id)
            toastMessage = tr("Bookmark removed", "Marcador eliminado")
        } else {
            val label = loaded.chapterTitleFor(sectionIndex)
            database.putBookmark(PdfBookmarkEntity(book.id, sectionIndex, label))
            bookmarks = database.queryBookmarks(book.id)
            toastMessage = tr("Bookmarked: $label", "Marcador guardado: $label")
        }
    }

    val isBookmarked = bookmarks.any { it.page == sectionIndex }
    val loadedBook = epubBook
    val chapterTitle = remember(loadedBook, sectionIndex) {
        loadedBook?.chapterTitleFor(sectionIndex) ?: book.title
    }
    val overallProgress = remember(loadedBook, sectionIndex, currentSectionFraction) {
        loadedBook?.overallProgress(sectionIndex, currentSectionFraction) ?: 0f
    }
    val overallPercent = (overallProgress * 100f).roundToInt().coerceIn(0, 100)
    val chapterTicks = remember(loadedBook) { loadedBook?.chapterTicks().orEmpty() }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.backdrop)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    ev.key == Key.Escape -> {
                        if (activeFootnote != null) activeFootnote = null
                        else onClose()
                        true
                    }
                    ev.key == Key.F11 -> { onToggleFullscreen(); true }
                    ev.isCtrlPressed && ev.key == Key.F -> {
                        leftPanelOpen = true
                        leftTab = ReaderLeftTab.SEARCH
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.T -> {
                        if (leftPanelOpen && leftTab == ReaderLeftTab.TOC) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = ReaderLeftTab.TOC }
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.B -> { toggleBookmark(); true }
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> {
                        updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp + 1f).coerceAtMost(32f)) }
                        true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> {
                        updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp - 1f).coerceAtLeast(13f)) }
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.Zero -> {
                        updateTypography { it.copy(fontSizeSp = 18f) }
                        true
                    }
                    ev.key == Key.DirectionRight || ev.key == Key.PageDown || ev.key == Key.Spacebar -> {
                        stepPage(if (isRtl) -1 else 1); true
                    }
                    ev.key == Key.DirectionLeft || ev.key == Key.PageUp -> {
                        stepPage(if (isRtl) 1 else -1); true
                    }
                    else -> false
                }
            },
    ) {
        // Docked Resizable Left Panel (TOC / Bookmarks / Search / Typography & Appearance)
        var readerPanelWidthDp by remember(preferences.readerPanelWidthDp) {
            mutableStateOf(preferences.effectiveReaderPanelWidthDp.toFloat())
        }
        if (leftPanelOpen) {
            Surface(color = Ink.Surface, modifier = Modifier.width(readerPanelWidthDp.dp).fillMaxHeight()) {
                Column(Modifier.fillMaxSize()) {
                    // Header row: Back to library + book title + bookmark + collapse
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                            Icon(Symbols.Back, t("Back to library", "Volver a la biblioteca"), tint = Ink.Text, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Ink.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = ::toggleBookmark, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Symbols.Bookmark,
                                t("Bookmark", "Marcador"),
                                tint = if (isBookmarked) Ink.Accent else Ink.Muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                leftPanelOpen = false
                                onUpdatePreferences { it.copy(readerLeftPanelOpen = false) }
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Symbols.Close, t("Hide panel", "Ocultar panel"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                    }

                    // 4-tab bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 2.dp)
                            .background(Ink.Raised, RoundedCornerShape(9.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val tabs = listOf(
                            ReaderLeftTab.TOC to Symbols.Toc,
                            ReaderLeftTab.BOOKMARKS to Symbols.Bookmark,
                            ReaderLeftTab.SEARCH to Symbols.Search,
                            ReaderLeftTab.DISPLAY to Symbols.Settings,
                        )
                        tabs.forEach { (tab, icon) ->
                            val active = leftTab == tab
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { leftTab = tab }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(icon, tab.name, tint = if (active) Ink.Accent else Ink.Muted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    HorizontalDivider(Modifier.padding(top = 8.dp), color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (leftTab) {
                            ReaderLeftTab.TOC -> {
                                val entries = loadedBook?.toc.orEmpty()
                                if (entries.isEmpty()) {
                                    // Fallback chapter list from spine
                                    val spine = loadedBook?.spine.orEmpty()
                                    LazyColumn(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        itemsIndexed(spine) { idx, _ ->
                                            val active = idx == sectionIndex
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                                    .clickable { jumpToTarget(idx, recordReturn = true) }
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                            ) {
                                                Text(
                                                    t("Section ${idx + 1}", "Sección ${idx + 1}"),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (active) Ink.Accent else Ink.Text,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    val activeTocIdx = entries.indexOfFirst { it.section == sectionIndex && it.depth == 0 }
                                        .takeIf { it >= 0 }
                                        ?: entries.indexOfFirst { it.section == sectionIndex }
                                            .takeIf { it >= 0 }
                                        ?: entries.indexOfLast { it.section < sectionIndex }
                                    LazyColumn(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        itemsIndexed(entries) { idx, item ->
                                            val active = idx == activeTocIdx
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { jumpToTarget(item.section, anchor = item.fragment, recordReturn = true) }
                                                    .padding(
                                                        start = (10 + item.depth.coerceAtMost(4) * 14).dp,
                                                        end = 10.dp,
                                                        top = 7.dp,
                                                        bottom = 7.dp,
                                                    ),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = item.label.ifBlank { t("Section ${item.section + 1}", "Sección ${item.section + 1}") },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (active) Ink.Accent else Ink.Text,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            ReaderLeftTab.BOOKMARKS -> {
                                if (bookmarks.isEmpty()) {
                                    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            t("No bookmarks yet. Press Ctrl+B or tap the bookmark icon.", "Sin marcadores todavía. Pulsa Ctrl+B o el icono de marcador."),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Ink.Muted,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                } else {
                                    LazyColumn(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        itemsIndexed(bookmarks) { _, bm ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Ink.Raised)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { jumpToTarget(bm.page, recordReturn = true) }
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        bm.label.ifBlank { t("Section ${bm.page + 1}", "Sección ${bm.page + 1}") },
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = Ink.Text,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        t("Section ${bm.page + 1}", "Sección ${bm.page + 1}"),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = Ink.Muted,
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        db?.deleteBookmark(book.id, bm.page)
                                                        bookmarks = db?.queryBookmarks(book.id).orEmpty()
                                                    },
                                                    modifier = Modifier.size(26.dp),
                                                ) {
                                                    Icon(Symbols.Close, t("Remove", "Eliminar"), tint = Ink.Muted, modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            ReaderLeftTab.SEARCH -> {
                                Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = { next ->
                                            searchQuery = next
                                            searchJob?.cancel()
                                            val loaded = epubBook
                                            if (next.trim().length < 2 || loaded == null) {
                                                searchResults = emptyList()
                                                activeSearchIdx = -1
                                                searching = false
                                            } else {
                                                searchJob = scope.launch {
                                                    delay(220L)
                                                    searching = true
                                                    val found = withContext(Dispatchers.IO) { loaded.search(next) }
                                                    searchResults = found
                                                    activeSearchIdx = if (found.isNotEmpty()) 0 else -1
                                                    searching = false
                                                }
                                            }
                                        },
                                        placeholder = { Text(t("Search in book…", "Buscar en el libro…"), style = MaterialTheme.typography.bodySmall) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (searching) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink.Accent)
                                    } else if (searchQuery.trim().length >= 2) {
                                        Text(
                                            t("${searchResults.size} matches", "${searchResults.size} coincidencias"),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Ink.Muted,
                                        )
                                    }
                                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        itemsIndexed(searchResults) { idx, hit ->
                                            val active = idx == activeSearchIdx
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Ink.Raised)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable {
                                                        activeSearchIdx = idx
                                                        jumpToTarget(hit.section, blockIdx = hit.blockIndex, recordReturn = true)
                                                    }
                                                    .padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Text(
                                                    hit.chapterTitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Ink.Accent,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    hit.snippet,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Ink.Text,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            ReaderLeftTab.DISPLAY -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(t("Layout", "Disposición"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                    ReaderModeSegmentedGrid(
                                        selected = mode,
                                        onSelect = { next ->
                                            mode = next
                                            onUpdatePreferences { it.copy(mode = next) }
                                        },
                                    )

                                    Text(t("Theme", "Tema"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                    ReaderPageThemeTray(
                                        selected = pageTheme,
                                        onSelect = { next ->
                                            pageTheme = next
                                            onUpdatePreferences { it.copy(pageTheme = next) }
                                        },
                                    )

                                    Text(t("Typography", "Tipografía"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                    // Font family segmented control
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Ink.Raised, RoundedCornerShape(10.dp))
                                            .padding(3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        EpubFontFamily.entries.forEach { fam ->
                                            val active = typography.fontFamily == fam
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { updateTypography { it.copy(fontFamily = fam) } }
                                                    .padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = fam.label,
                                                    fontFamily = fam.composeFamily,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (active) Ink.Accent else Ink.Muted,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            }
                                        }
                                    }

                                    // Font size controls
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(t("Font size", "Tamaño de fuente"), style = MaterialTheme.typography.bodySmall, color = Ink.Text, modifier = Modifier.weight(1f))
                                            Text("${typography.clampedFontSizeSp.roundToInt()} pt", style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                        }
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = { updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp - 1f).coerceAtLeast(13f)) } },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(30.dp),
                                            ) { Text("A−", style = MaterialTheme.typography.labelSmall) }
                                            ReaderSlimSlider(
                                                value = typography.clampedFontSizeSp,
                                                valueRange = 13f..32f,
                                                onValueChange = { v -> updateTypography { it.copy(fontSizeSp = v) } },
                                                modifier = Modifier.weight(1f),
                                            )
                                            OutlinedButton(
                                                onClick = { updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp + 1f).coerceAtMost(32f)) } },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(30.dp),
                                            ) { Text("A+", style = MaterialTheme.typography.labelSmall) }
                                        }
                                    }

                                    // Line spacing slider
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(t("Line spacing", "Interlineado"), style = MaterialTheme.typography.bodySmall, color = Ink.Text, modifier = Modifier.weight(1f))
                                            Text(String.format("%.2f×", typography.clampedLineHeight), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                        }
                                        ReaderSlimSlider(
                                            value = typography.clampedLineHeight,
                                            valueRange = 1.2f..2.1f,
                                            onValueChange = { v -> updateTypography { it.copy(lineHeightMultiplier = v) } },
                                        )
                                    }

                                    // Margins
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(t("Margins", "Márgenes"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Ink.Raised, RoundedCornerShape(10.dp))
                                                .padding(3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            listOf(
                                                0 to t("Compact", "Compactos"),
                                                1 to t("Balanced", "Equilibrados"),
                                                2 to t("Wide", "Amplios"),
                                            ).forEach { (lvl, label) ->
                                                val active = typography.clampedMarginLevel == lvl
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(7.dp))
                                                        .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                                        .pointerHoverIcon(PointerIcon.Hand)
                                                        .clickable { updateTypography { it.copy(marginLevel = lvl) } }
                                                        .padding(vertical = 7.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        label,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (active) Ink.Accent else Ink.Muted,
                                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    ReaderFlatSwitchRow(
                                        title = t("Justify text", "Justificar texto"),
                                        checked = typography.justify,
                                        onCheckedChange = { v -> updateTypography { it.copy(justify = v) } },
                                    )

                                    // Dimming
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(t("Dimming", "Atenuación"), style = MaterialTheme.typography.bodySmall, color = Ink.Text, modifier = Modifier.weight(1f))
                                            Text("${(dimming * 100f).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                        }
                                        ReaderSlimSlider(
                                            value = dimming,
                                            valueRange = 0f..0.7f,
                                            onValueChange = { v ->
                                                dimming = v
                                                onUpdatePreferences { it.copy(pdfDimming = v) }
                                            },
                                        )
                                    }

                                    Text(t("Progress bar", "Barra de progreso"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                                    ReaderProgressBarPositionPicker(
                                        selected = progressBarPosition,
                                        onSelect = { next ->
                                            progressBarPosition = next
                                            onUpdatePreferences { it.copy(readerProgressBarPosition = next) }
                                        },
                                    )

                                    ReaderFlatSwitchRow(
                                        title = t("Mini HUD", "Mini indicador"),
                                        checked = miniHud,
                                        onCheckedChange = { v ->
                                            miniHud = v
                                            onUpdatePreferences { it.copy(readerMiniHud = v) }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            ResizablePanelDivider(
                currentWidthDp = readerPanelWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_READER_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_READER_PANEL_DP.toFloat(),
                dragDirection = 1f,
                onWidthPreview = { readerPanelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(readerPanelWidthDp = committed) } },
            )
        } else {
            StaticPanelDivider()
        }

        // Main EPUB Reading Viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { viewportSize = it }
                .onPointerEvent(PointerEventType.Scroll) { ev ->
                    if (mode == ReadingMode.CONTINUOUS) return@onPointerEvent
                    val deltaY = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (abs(deltaY) > 0.1f) {
                        stepPage(if (deltaY > 0f) 1 else -1)
                    }
                },
        ) {
            if (loadError != null) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(t("Unable to open EPUB", "No se pudo abrir el EPUB"), style = MaterialTheme.typography.titleMedium, color = Ink.Error)
                    Text(loadError!!, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    OutlinedButton(onClick = onClose) { Text(t("Back to library", "Volver a la biblioteca")) }
                }
            } else if (loadedBook == null || currentSection == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Ink.Accent)
            } else {
                val sec = currentSection!!

                if (mode == ReadingMode.CONTINUOUS) {
                    // Foliate Scrolled Mode
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startInset, end = endInset, top = topInset, bottom = bottomInset),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Surface(
                            color = palette.pageBackground,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, palette.rule.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .widthIn(max = 780.dp)
                                .fillMaxWidth()
                                .fillMaxHeight(),
                        ) {
                            SelectionContainer {
                                LazyColumn(
                                    state = continuousListState,
                                    contentPadding = PaddingValues(horizontal = marginHorizontalDp, vertical = 32.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    if (sectionIndex > 0) {
                                        item(key = "prev_chap") {
                                            TextButton(
                                                onClick = { jumpToTarget(sectionIndex - 1, fraction = 0f) },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Icon(Symbols.Back, null, modifier = Modifier.size(16.dp), tint = palette.link)
                                                Spacer(Modifier.width(6.dp))
                                                Text(t("Previous chapter", "Capítulo anterior"), color = palette.link)
                                            }
                                        }
                                    }
                                    itemsIndexed(sec.blocks, key = { idx, _ -> "blk_${sec.index}_$idx" }) { idx, block ->
                                        DesktopEpubBlockView(
                                            block = block,
                                            book = loadedBook,
                                            imageCache = imageCache,
                                            typography = typography,
                                            palette = palette,
                                            searchQuery = searchQuery,
                                            onLinkClick = ::handleLinkClick,
                                        )
                                    }
                                    if (sectionIndex < loadedBook.sectionCount - 1) {
                                        item(key = "next_chap") {
                                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = palette.rule)
                                            Button(
                                                onClick = { jumpToTarget(sectionIndex + 1, fraction = 0f) },
                                                colors = ButtonDefaults.buttonColors(containerColor = palette.link, contentColor = palette.pageBackground),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(t("Next chapter", "Siguiente capítulo"))
                                                Spacer(Modifier.width(6.dp))
                                                Icon(Symbols.Forward, null, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Foliate Paginated Mode (Single Page OR 2-Column Book Spread!)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startInset, end = endInset, top = topInset, bottom = bottomInset)
                            .pointerInput(isRtl, pages.size, sectionIndex) {
                                detectTapGestures { offset ->
                                    if (size.width <= 0) return@detectTapGestures
                                    val xFrac = offset.x / size.width
                                    if (xFrac < 0.14f) stepPage(if (isRtl) 1 else -1)
                                    else if (xFrac > 0.86f) stepPage(if (isRtl) -1 else 1)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val sheetMaxW = if (paired) 1280.dp else 780.dp
                        Surface(
                            color = palette.pageBackground,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.5.dp, palette.rule.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .widthIn(max = sheetMaxW)
                                .fillMaxWidth()
                                .fillMaxHeight()
                                .shadow(6.dp, RoundedCornerShape(6.dp)),
                        ) {
                            if (paired) {
                                val firstPage = pages.getOrNull(pageInSection)
                                val secondPage = pages.getOrNull(pageInSection + 1)
                                val leftPage = if (isRtl) secondPage else firstPage
                                val rightPage = if (isRtl) firstPage else secondPage
                                val leftIdx = if (isRtl) pageInSection + 1 else pageInSection
                                val rightIdx = if (isRtl) pageInSection else pageInSection + 1
                                Row(Modifier.fillMaxSize()) {
                                    // Left page of book spread
                                    DesktopEpubPageColumn(
                                        page = leftPage,
                                        headerText = book.title,
                                        footerText = if (leftPage != null) "${leftIdx + 1} / ${pages.size}" else "",
                                        horizontalPadding = marginHorizontalDp,
                                        book = loadedBook,
                                        imageCache = imageCache,
                                        typography = typography,
                                        palette = palette,
                                        searchQuery = searchQuery,
                                        onLinkClick = ::handleLinkClick,
                                        onContentAreaMeasured = { measuredColumnSize = it },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                    // Subtle Foliate book-fold center spine shadow
                                    Box(
                                        modifier = Modifier
                                            .width(14.dp)
                                            .fillMaxHeight()
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(
                                                        Color.Transparent,
                                                        Color.Black.copy(alpha = if (pageTheme == PageTheme.DARK || pageTheme == PageTheme.NIGHT) 0.28f else 0.07f),
                                                        Color.Transparent,
                                                    ),
                                                ),
                                            ),
                                    )
                                    // Right page of book spread
                                    DesktopEpubPageColumn(
                                        page = rightPage,
                                        headerText = chapterTitle,
                                        footerText = if (rightPage != null) "${rightIdx + 1} / ${pages.size} · $overallPercent%" else "$overallPercent%",
                                        horizontalPadding = marginHorizontalDp,
                                        book = loadedBook,
                                        imageCache = imageCache,
                                        typography = typography,
                                        palette = palette,
                                        searchQuery = searchQuery,
                                        onLinkClick = ::handleLinkClick,
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                }
                            } else {
                                val currentPage = pages.getOrNull(pageInSection)
                                DesktopEpubPageColumn(
                                    page = currentPage,
                                    headerText = chapterTitle,
                                    footerText = "${pageInSection + 1} / ${pages.size.coerceAtLeast(1)} · $overallPercent%",
                                    horizontalPadding = marginHorizontalDp,
                                    book = loadedBook,
                                    imageCache = imageCache,
                                    typography = typography,
                                    palette = palette,
                                    searchQuery = searchQuery,
                                    onLinkClick = ::handleLinkClick,
                                    onContentAreaMeasured = { measuredColumnSize = it },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }

            // Floating expand-sidebar button when left panel is hidden
            if (!leftPanelOpen) {
                Row(
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        color = Ink.Surface.copy(alpha = 0.88f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.65f)),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                                Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text, modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = {
                                    leftPanelOpen = true
                                    onUpdatePreferences { it.copy(readerLeftPanelOpen = true) }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Symbols.Toc, t("Show panel", "Mostrar panel"), tint = Ink.Accent, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            // Mini HUD pill when enabled
            if (miniHud && loadedBook != null) {
                Surface(
                    color = Ink.Surface.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                ) {
                    Text(
                        text = "$overallPercent% · ${pageInSection + 1}/${pages.size.coerceAtLeast(1)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Text,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            // Return anchor pill after internal link jump
            returnPosition?.let { (retSec, retFrac) ->
                Surface(
                    color = Ink.Surface.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.75.dp, Ink.Accent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 18.dp, bottom = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 82.dp else 18.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable {
                                returnPosition = null
                                jumpToTarget(retSec, fraction = retFrac, recordReturn = false)
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Symbols.Back, null, tint = Ink.Accent, modifier = Modifier.size(14.dp))
                        Text(t("Return to previous spot", "Volver al punto anterior"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                    }
                }
            }

            // Foliate-style overall progress bar
            if (loadedBook != null && progressBarPosition != ReaderProgressBarPosition.HIDDEN) {
                val counterText = if (mode == ReadingMode.CONTINUOUS) {
                    t("Ch. ${sectionIndex + 1}/${loadedBook.sectionCount} · $overallPercent%", "Cap. ${sectionIndex + 1}/${loadedBook.sectionCount} · $overallPercent%")
                } else {
                    val pageSpan = if (paired && pageInSection + 1 < pages.size) {
                        "${pageInSection + 1}–${pageInSection + 2} / ${pages.size}"
                    } else {
                        "${pageInSection + 1} / ${pages.size.coerceAtLeast(1)}"
                    }
                    "$pageSpan · $overallPercent%"
                }
                DesktopReaderProgressBar(
                    position = progressBarPosition,
                    currentPage = (overallProgress * 1000f).roundToInt().coerceIn(0, 1000),
                    pageCount = 1001,
                    title = chapterTitle,
                    rtl = isRtl,
                    counterTextOverride = counterText,
                    onScrubToPage = { permille ->
                        val (secIdx, secFrac) = loadedBook.positionForOverallProgress(permille / 1000f)
                        jumpToTarget(secIdx, fraction = secFrac)
                    },
                )
            }

            // Dimming overlay
            if (dimming > 0.01f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming)))
            }

            // Toast notification
            toastMessage?.let { msg ->
                Surface(
                    color = Ink.Surface.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.5.dp, Ink.Line),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = Ink.Text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
    }

    // Foliate-style Footnote Popover Dialog
    activeFootnote?.let { note ->
        AlertDialog(
            onDismissRequest = { activeFootnote = null },
            containerColor = Ink.Surface,
            titleContentColor = Ink.Text,
            textContentColor = Ink.Text,
            title = {
                Text(
                    t("Footnote ${note.label}", "Nota ${note.label}"),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    note.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Text,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { activeFootnote = null }) {
                    Text(t("Close", "Cerrar"))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val target = note.target
                        activeFootnote = null
                        jumpToTarget(target.section, anchor = target.fragment, recordReturn = true)
                    },
                ) {
                    Text(t("Go to note", "Ir a la nota"))
                }
            },
        )
    }
}

@Composable
private fun DesktopEpubPageColumn(
    page: EpubPage?,
    headerText: String,
    footerText: String,
    horizontalPadding: Dp,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
    onContentAreaMeasured: ((IntSize) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = horizontalPadding, vertical = 18.dp),
    ) {
        // Foliate running header
        Text(
            text = headerText,
            style = MaterialTheme.typography.labelSmall,
            color = palette.mutedText.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        )

        // Page content slices
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { if (it.width > 0 && it.height > 0) onContentAreaMeasured?.invoke(it) },
        ) {
            if (page != null) {
                SelectionContainer {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy((typography.clampedFontSizeSp * 0.56f).dp),
                    ) {
                        page.slices.forEach { slice ->
                            DesktopEpubSliceView(
                                slice = slice,
                                book = book,
                                imageCache = imageCache,
                                typography = typography,
                                palette = palette,
                                searchQuery = searchQuery,
                                onLinkClick = onLinkClick,
                            )
                        }
                    }
                }
            }
        }

        // Foliate running footer
        Text(
            text = footerText,
            style = MaterialTheme.typography.labelSmall,
            color = palette.mutedText.copy(alpha = 0.78f),
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        )
    }
}

@Composable
private fun DesktopEpubSliceView(
    slice: EpubPageSlice,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    when (slice) {
        is EpubPageSlice.Heading -> {
            EpubInteractiveText(
                text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                style = EpubPaginator.textStyleForHeading(slice.level, typography, palette.text),
                onLinkClick = onLinkClick,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            )
        }
        is EpubPageSlice.Paragraph -> {
            EpubInteractiveText(
                text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                style = EpubPaginator.textStyleForBody(typography, palette.text, slice.align, indentFirstLine = slice.indent),
                onLinkClick = onLinkClick,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is EpubPageSlice.Blockquote -> {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(palette.quoteBar))
                Spacer(Modifier.width(12.dp))
                EpubInteractiveText(
                    text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                    style = EpubPaginator.textStyleForBody(typography, palette.mutedText, EpubTextAlign.START, indentFirstLine = false, italic = true),
                    onLinkClick = onLinkClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        is EpubPageSlice.ListItem -> {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = (slice.depth * 18).dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (slice.isContinuation) "" else slice.marker,
                    style = EpubPaginator.textStyleForBody(typography, palette.mutedText, EpubTextAlign.START),
                    modifier = Modifier.widthIn(min = 16.dp),
                )
                EpubInteractiveText(
                    text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                    style = EpubPaginator.textStyleForBody(typography, palette.text, EpubTextAlign.START),
                    onLinkClick = onLinkClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        is EpubPageSlice.CodeBlock -> {
            Surface(
                color = palette.codeBackground,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = slice.text,
                    style = EpubPaginator.textStyleForCode(typography, palette.text),
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        is EpubPageSlice.Image -> {
            val maxHDp = with(LocalDensity.current) { slice.maxHeightPx.toDp() }
            DesktopEpubImageBlock(book, imageCache, slice.resourcePath, slice.alt, slice.caption, maxHDp, palette)
        }
        is EpubPageSlice.Table -> {
            DesktopEpubTableBlock(slice.rows, slice.hasHeader, typography, palette)
        }
        is EpubPageSlice.HorizontalRule -> {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = palette.rule)
        }
    }
}

@Composable
private fun DesktopEpubBlockView(
    block: EpubBlock,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    when (block) {
        is EpubBlock.Heading -> DesktopEpubSliceView(EpubPageSlice.Heading(0, block.level, block.text), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Paragraph -> DesktopEpubSliceView(EpubPageSlice.Paragraph(0, block.text, block.indent, block.align, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Blockquote -> DesktopEpubSliceView(EpubPageSlice.Blockquote(0, block.text, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.ListItem -> DesktopEpubSliceView(EpubPageSlice.ListItem(0, block.marker, block.depth, block.text, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.CodeBlock -> DesktopEpubSliceView(EpubPageSlice.CodeBlock(0, block.text), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Image -> DesktopEpubImageBlock(book, imageCache, block.resourcePath, block.alt, block.caption, 420.dp, palette)
        is EpubBlock.Table -> DesktopEpubTableBlock(block.rows, block.hasHeader, typography, palette)
        is EpubBlock.HorizontalRule -> HorizontalDivider(Modifier.padding(vertical = 10.dp), color = palette.rule)
    }
}

@Composable
private fun EpubInteractiveText(
    text: AnnotatedString,
    style: androidx.compose.ui.text.TextStyle,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val hasLinks = remember(text) { text.getStringAnnotations(EpubBook.TAG_EPUB_HREF, 0, text.length).isNotEmpty() }
    Text(
        text = text,
        style = style,
        onTextLayout = { layoutResult = it },
        modifier = modifier.then(
            if (hasLinks) {
                Modifier.pointerInput(text) {
                    detectTapGestures { pos ->
                        val layout = layoutResult ?: return@detectTapGestures
                        val offset = layout.getOffsetForPosition(pos)
                        val href = text.getStringAnnotations(EpubBook.TAG_EPUB_HREF, offset, offset).firstOrNull()
                        if (href != null) {
                            val isNote = text.getStringAnnotations(EpubBook.TAG_EPUB_NOTEREF, offset, offset).isNotEmpty()
                            val label = text.text.substring(href.start, href.end).trim()
                            onLinkClick(href.item, isNote, label)
                        }
                    }
                }
            } else Modifier,
        ),
    )
}

@Composable
private fun DesktopEpubImageBlock(
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    resourcePath: String,
    alt: String,
    caption: String?,
    maxHeight: Dp,
    palette: EpubThemePalette,
) {
    var bmp by remember(resourcePath) { mutableStateOf(imageCache[resourcePath]) }
    LaunchedEffect(resourcePath) {
        if (bmp == null) {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = book.image(resourcePath)
                    SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
                }.getOrNull()
            }
            if (decoded != null) {
                imageCache[resourcePath] = decoded
                bmp = decoded
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val loaded = bmp
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = alt.ifBlank { caption.orEmpty() },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .clip(RoundedCornerShape(4.dp)),
            )
        }
        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = palette.mutedText,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DesktopEpubTableBlock(
    rows: List<List<String>>,
    hasHeader: Boolean,
    typography: EpubTypography,
    palette: EpubThemePalette,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, palette.rule, RoundedCornerShape(6.dp))
            .clip(RoundedCornerShape(6.dp)),
    ) {
        rows.forEachIndexed { rIdx, cells ->
            if (rIdx > 0) HorizontalDivider(color = palette.rule.copy(alpha = 0.6f), thickness = 0.5.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (hasHeader && rIdx == 0) palette.codeBackground else Color.Transparent)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                cells.forEach { cell ->
                    Text(
                        text = cell,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = typography.fontFamily.composeFamily,
                            fontWeight = if (hasHeader && rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = palette.text,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
