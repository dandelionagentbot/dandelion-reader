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
import androidx.compose.ui.graphics.luminance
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
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.OpenRouterModel
import app.dandelion.reader.ai.ReaderAiController
import app.dandelion.reader.ai.ReaderAiConversationPanel
import app.dandelion.reader.ai.ReaderAiState
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.epub.*
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.ui.DesktopActionRow
import app.dandelion.reader.ui.DesktopOpenRouterConfigDialog
import app.dandelion.reader.ui.DesktopSearchBar
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.ResizablePanelDivider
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
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified Desktop EPUB Reader sharing the exact chrome, 56dp left tool rail, resizable left panel,
 * progress bar, Mini-HUD, and zoom preset cycling with [DesktopPdfReader], plus Foliate-style
 * pagination, custom `.ttf` typography, and footnote popovers.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopEpubReader(
    book: BookEntity,
    epubFile: File,
    initialProgress: ReadingProgress?,
    preferences: DesktopAppPreferences,
    db: DesktopDatabase?,
    openRouterConfig: OpenRouterConfig = OpenRouterConfig(),
    onSaveOpenRouter: (OpenRouterConfig) -> Unit = {},
    onClearOpenRouter: () -> Unit = {},
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onSaveProgress: (ReadingProgress) -> Unit,
    onRecordSession: (ReadingSessionEntity) -> Unit,
    onToggleFullscreen: () -> Unit,
    onClose: () -> Unit,
    fontsDir: File = DesktopPaths.defaultAppDataDir().resolve("fonts"),
    initialLeftPanelTab: ReaderLeftTab? = null,
    initialLeftPanelOpen: Boolean? = null,
    initialSearchQuery: String = "",
    initialZoomPreset: ReaderZoomPreset = ReaderZoomPreset.ACTUAL_100,
    initialAiStateOverride: ReaderAiState? = null,
    initialShowOpenRouterDialog: Boolean = false,
    initialOpenRouterModelsOverride: List<OpenRouterModel>? = null,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val focusRequester = remember { FocusRequester() }

    var epubBook by remember(epubFile) { mutableStateOf<EpubBook?>(null) }
    var loadError by remember(epubFile) { mutableStateOf<String?>(null) }
    var currentSection by remember(epubFile) { mutableStateOf<EpubSection?>(null) }
    var bookmarks by remember(book.id) { mutableStateOf(db?.queryBookmarks(book.id).orEmpty()) }

    val epubModes = remember { listOf(ReadingMode.CONTINUOUS, ReadingMode.BOOK, ReadingMode.DOUBLE_PAGE) }
    var mode by remember {
        mutableStateOf((initialProgress?.mode ?: preferences.mode).let { if (it == ReadingMode.PAPER) ReadingMode.BOOK else it })
    }
    var pageTheme by remember { mutableStateOf(preferences.pageTheme) }
    var dimming by remember { mutableStateOf(preferences.pdfDimming) }
    var doublePageRtl by remember { mutableStateOf(preferences.pdfDoublePageRtl) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var progressBarPosition by remember { mutableStateOf(preferences.readerProgressBarPosition) }
    var zoomPreset by remember { mutableStateOf(initialZoomPreset) }

    var customFonts by remember(fontsDir) { mutableStateOf(EpubCustomFonts.listCustomFonts(fontsDir)) }
    var storedFontKey by remember { mutableStateOf(preferences.epubFontFamily) }
    val resolvedCustomFile = remember(storedFontKey, customFonts, fontsDir) {
        EpubCustomFonts.resolveStoredFontFile(storedFontKey, fontsDir)
    }
    val resolvedCustomFamily = remember(resolvedCustomFile) {
        resolvedCustomFile?.let { DesktopCustomFontLoader.load(it) }
    }

    var typography by remember {
        mutableStateOf(
            EpubTypography(
                fontFamily = EpubFontFamily.fromStored(preferences.epubFontFamily),
                customFontFamily = resolvedCustomFamily,
                customFontKey = EpubCustomFonts.customFileNameOrNull(preferences.epubFontFamily)?.takeIf { resolvedCustomFamily != null },
                fontSizeSp = preferences.epubFontSizeSp,
                lineHeightMultiplier = preferences.epubLineHeight,
                marginLevel = preferences.epubMargins,
                justify = preferences.epubJustify,
            ),
        )
    }
    LaunchedEffect(resolvedCustomFamily, storedFontKey) {
        val customName = EpubCustomFonts.customFileNameOrNull(storedFontKey)?.takeIf { resolvedCustomFamily != null }
        typography = typography.copy(
            fontFamily = if (customName == null) EpubFontFamily.fromStored(storedFontKey) else typography.fontFamily,
            customFontFamily = resolvedCustomFamily,
            customFontKey = customName,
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
    var showJumpDialog by remember { mutableStateOf(false) }
    var showOpenRouterDialog by remember { mutableStateOf(initialShowOpenRouterDialog) }
    var toastMessage by remember { mutableStateOf<String?>(null) }
    val aiController = remember(book.id, epubFile) {
        ReaderAiController(
            scope = scope,
            bookTitle = book.title,
            bookAuthor = book.author,
            totalPages = (initialProgress?.pageCount ?: 0).coerceAtLeast(0),
            isEpub = true,
        )
    }
    val liveAiState by aiController.state.collectAsState()
    val aiState = initialAiStateOverride ?: liveAiState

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
    val paired = mode.isDoublePage || (mode == ReadingMode.BOOK && preferences.pdfDoublePageAutoWide && wide)
    val isRtl = (paired && doublePageRtl) || (epubBook?.rtl == true && mode != ReadingMode.BOOK)
    val palette = remember(pageTheme) { EpubThemeColors.palette(pageTheme) }

    val imageCache = remember(epubFile) { HashMap<String, ImageBitmap>() }
    val continuousListState = rememberLazyListState()

    fun selectBuiltInFont(family: EpubFontFamily) {
        storedFontKey = family.name
        typography = typography.copy(fontFamily = family, customFontFamily = null, customFontKey = null)
        onUpdatePreferences { it.copy(epubFontFamily = family.name) }
    }

    fun selectCustomFont(entry: CustomFontEntry) {
        val loaded = DesktopCustomFontLoader.load(entry.file)
        if (loaded == null) {
            toastMessage = tr("Unable to load font ${entry.displayName}", "No se pudo cargar la fuente ${entry.displayName}")
            return
        }
        val key = EpubCustomFonts.storedKey(entry.fileName)
        storedFontKey = key
        typography = typography.copy(customFontFamily = loaded, customFontKey = entry.fileName)
        onUpdatePreferences { it.copy(epubFontFamily = key) }
        toastMessage = tr("Font: ${entry.displayName}", "Fuente: ${entry.displayName}")
    }

    fun updateTypography(transform: (EpubTypography) -> EpubTypography) {
        val next = transform(typography)
        typography = next
        val fontKeyToStore = next.customFontKey?.let(EpubCustomFonts::storedKey) ?: next.fontFamily.name
        storedFontKey = fontKeyToStore
        onUpdatePreferences {
            it.copy(
                epubFontFamily = fontKeyToStore,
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
    val baseTopInset = if (progressBarPosition == ReaderProgressBarPosition.TOP) 72.dp else 18.dp
    val baseBottomInset = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 76.dp else 18.dp
    val baseStartInset = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 60.dp else 18.dp
    val baseEndInset = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 60.dp else 18.dp

    val topInset = if (zoomPreset == ReaderZoomPreset.FIT_HEIGHT) 0.dp else baseTopInset
    val bottomInset = if (zoomPreset == ReaderZoomPreset.FIT_HEIGHT) 0.dp else baseBottomInset
    val startInset = if (zoomPreset == ReaderZoomPreset.FIT_WIDTH) 0.dp else baseStartInset
    val endInset = if (zoomPreset == ReaderZoomPreset.FIT_WIDTH) 0.dp else baseEndInset

    val viewportWDp = with(density) { viewportSize.width.toDp().value }.coerceAtLeast(240f)
    val viewportHDp = with(density) { viewportSize.height.toDp().value }.coerceAtLeast(240f)
    val defaultMaxSheetW = if (paired && mode != ReadingMode.CONTINUOUS) 1280f else 780f
    val defaultSheetW = min(defaultMaxSheetW, (viewportWDp - baseStartInset.value - baseEndInset.value).coerceAtLeast(180f))
    val defaultSheetH = (viewportHDp - baseTopInset.value - baseBottomInset.value).coerceAtLeast(180f)
    val epubFitWidthZoom = (viewportWDp / defaultSheetW.coerceAtLeast(1f)).coerceIn(1f, 4f)
    val epubFitHeightZoom = (viewportHDp / defaultSheetH.coerceAtLeast(1f)).coerceIn(1f, 4f)
    val epubDisplayZoom = when (zoomPreset) {
        ReaderZoomPreset.ACTUAL_100 -> typography.clampedFontSizeSp / 18f
        ReaderZoomPreset.FIT_WIDTH -> epubFitWidthZoom
        ReaderZoomPreset.FIT_HEIGHT -> epubFitHeightZoom
        ReaderZoomPreset.CUSTOM -> typography.clampedFontSizeSp / 18f
    }

    val columnDimsPx = remember(measuredColumnSize, viewportSize, paired, zoomPreset, marginHorizontalDp, topInset, bottomInset, startInset, endInset, density) {
        if (measuredColumnSize.width >= 120 && measuredColumnSize.height >= 120) {
            measuredColumnSize.width to measuredColumnSize.height
        } else if (viewportSize.width <= 0 || viewportSize.height <= 0) {
            0 to 0
        } else {
            val availW = (viewportSize.width - with(density) { (startInset + endInset).roundToPx() }).coerceAtLeast(240)
            val availH = (viewportSize.height - with(density) { (topInset + bottomInset).roundToPx() }).coerceAtLeast(240)
            val maxSheetW = if (zoomPreset == ReaderZoomPreset.FIT_WIDTH) {
                availW
            } else if (paired) {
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
            aiController.resetContext()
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

    fun toggleLeftTab(tab: ReaderLeftTab) {
        if (leftPanelOpen && leftTab == tab) {
            leftPanelOpen = false
            onUpdatePreferences { it.copy(readerLeftPanelOpen = false) }
        } else {
            leftPanelOpen = true
            leftTab = tab
            onUpdatePreferences { it.copy(readerLeftPanelOpen = true) }
        }
    }

    fun cycleZoomPreset() {
        val next = nextZoomPreset(zoomPreset)
        zoomPreset = next
        if (next == ReaderZoomPreset.ACTUAL_100) {
            toastMessage = next.toastLabel(typography.clampedFontSizeSp / 18f)
        } else {
            val z = if (next == ReaderZoomPreset.FIT_WIDTH) epubFitWidthZoom else epubFitHeightZoom
            toastMessage = next.toastLabel(z)
        }
    }

    val textInputActive = showOpenRouterDialog || showJumpDialog ||
        (leftPanelOpen && (leftTab == ReaderLeftTab.AI || leftTab == ReaderLeftTab.SEARCH))
    Box(modifier = Modifier.fillMaxSize()) {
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
                        if (showOpenRouterDialog) showOpenRouterDialog = false
                        else if (activeFootnote != null) activeFootnote = null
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
                        toggleLeftTab(ReaderLeftTab.TOC)
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.B -> { toggleBookmark(); true }
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> {
                        val nextSize = (typography.clampedFontSizeSp + 1f).coerceAtMost(32f)
                        updateTypography { it.copy(fontSizeSp = nextSize) }
                        toastMessage = tr("Font size: ${nextSize.roundToInt()} pt", "Tamaño de fuente: ${nextSize.roundToInt()} pt")
                        true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> {
                        val nextSize = (typography.clampedFontSizeSp - 1f).coerceAtLeast(13f)
                        updateTypography { it.copy(fontSizeSp = nextSize) }
                        toastMessage = tr("Font size: ${nextSize.roundToInt()} pt", "Tamaño de fuente: ${nextSize.roundToInt()} pt")
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.Zero -> {
                        zoomPreset = ReaderZoomPreset.ACTUAL_100
                        updateTypography { it.copy(fontSizeSp = 18f) }
                        true
                    }
                    textInputActive -> false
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
        // =====================================================================
        // Left Column Tool Strip (unified 56dp rail matching DesktopPdfReader)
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
                    onClick = { toggleLeftTab(ReaderLeftTab.TOC) },
                )
                ReaderRailIconButton(
                    icon = Symbols.Bookmark,
                    tooltip = t("Bookmarks", "Marcadores"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.BOOKMARKS,
                    onClick = { toggleLeftTab(ReaderLeftTab.BOOKMARKS) },
                )
                ReaderRailIconButton(
                    icon = Symbols.Search,
                    tooltip = t("Search in book (Ctrl+F)", "Buscar en el libro (Ctrl+F)"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.SEARCH,
                    onClick = { toggleLeftTab(ReaderLeftTab.SEARCH) },
                )
                ReaderRailIconButton(
                    icon = Symbols.Settings,
                    tooltip = t("Reading & Display settings", "Ajustes de lectura y visualización"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.DISPLAY,
                    onClick = { toggleLeftTab(ReaderLeftTab.DISPLAY) },
                )
                // AI Assistant conversation button — always shown on desktop left sidebar
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (leftPanelOpen && leftTab == ReaderLeftTab.AI) Ink.Raised else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { toggleLeftTab(ReaderLeftTab.AI) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Symbols.Sparkle,
                        contentDescription = t("AI Assistant", "Asistente IA"),
                        tint = if (leftPanelOpen && leftTab == ReaderLeftTab.AI || aiState.hasConversation) Ink.Accent else Ink.Muted,
                        modifier = Modifier.size(19.dp),
                    )
                    if (aiState.hasConversation) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(5.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Ink.Accent)
                                .border(0.6.dp, Ink.Surface, CircleShape),
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)

                val modeIcon = when (mode) {
                    ReadingMode.CONTINUOUS -> Symbols.Continuous
                    ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                    else -> Symbols.Book
                }
                ReaderRailIconButton(
                    icon = modeIcon,
                    tooltip = t("Mode: ${mode.localizedLabel()}", "Modo: ${mode.localizedLabel()}"),
                    onClick = {
                        val idx = epubModes.indexOf(mode).coerceAtLeast(0)
                        mode = epubModes[(idx + 1) % epubModes.size]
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
                    icon = if (isBookmarked) Symbols.Check else Symbols.Pin,
                    tooltip = if (isBookmarked) t("Remove bookmark", "Quitar marcador") else t("Bookmark chapter", "Marcar capítulo"),
                    active = isBookmarked,
                    onClick = { toggleBookmark() },
                )

                Spacer(Modifier.weight(1f))

                // Zoom controls (click % to cycle 100% -> Fit Width -> Fit Height; +/- adjust font size)
                ReaderRailZoomControls(
                    zoom = epubDisplayZoom,
                    preset = zoomPreset,
                    onCyclePreset = ::cycleZoomPreset,
                    onZoomIn = {
                        val nextSize = (typography.clampedFontSizeSp + 1f).coerceAtMost(32f)
                        updateTypography { it.copy(fontSizeSp = nextSize) }
                        toastMessage = tr("Font size: ${nextSize.roundToInt()} pt", "Tamaño de fuente: ${nextSize.roundToInt()} pt")
                    },
                    onZoomOut = {
                        val nextSize = (typography.clampedFontSizeSp - 1f).coerceAtLeast(13f)
                        updateTypography { it.copy(fontSizeSp = nextSize) }
                        toastMessage = tr("Font size: ${nextSize.roundToInt()} pt", "Tamaño de fuente: ${nextSize.roundToInt()} pt")
                    },
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                ReaderRailIconButton(Symbols.Export, t("Reveal EPUB in Explorer", "Mostrar EPUB en el explorador"), onClick = { WindowsPlatform.openInFileManager(epubFile) })
            }
        }
        VerticalDivider(color = Ink.Line)

        // =====================================================================
        // Docked Resizable Left Panel (unified shell matching DesktopPdfReader)
        // =====================================================================
        if (leftPanelOpen) {
            var readerPanelWidthDp by remember(preferences.readerPanelWidthDp) {
                mutableStateOf(preferences.effectiveReaderPanelWidthDp.toFloat())
            }
            val effectivePanelWidthDp = if (leftTab == ReaderLeftTab.AI) max(readerPanelWidthDp, 384f) else readerPanelWidthDp
            val panelSubtitle = leftTab.localizedLabel() + if (loadedBook != null) {
                " · ${t("Ch. ${sectionIndex + 1}/${loadedBook.sectionCount}", "Cap. ${sectionIndex + 1}/${loadedBook.sectionCount}")} · $overallPercent%"
            } else ""
            if (leftTab == ReaderLeftTab.AI) {
                Surface(
                    color = Ink.Surface,
                    modifier = Modifier.width(effectivePanelWidthDp.dp).fillMaxHeight(),
                ) {
                    ReaderAiConversationPanel(
                        state = aiState,
                        config = openRouterConfig,
                        bookTitle = book.title,
                        currentPageZeroBased = sectionIndex,
                        totalPages = loadedBook?.sectionCount ?: 0,
                        isEpub = true,
                        onDraftChange = aiController::updateDraft,
                        onSend = { aiController.send(openRouterConfig, currentPageOneBased = sectionIndex + 1, totalPagesOverride = loadedBook?.sectionCount ?: 0) },
                        onStop = aiController::stop,
                        onResetContext = aiController::resetContext,
                        onAttachPages = { chapters ->
                            val loaded = loadedBook
                                ?: return@ReaderAiConversationPanel Result.failure(IllegalStateException("EPUB not loaded yet."))
                            DesktopReaderPageExtractor.extractEpubChapters(loaded, chapters)
                                .map { att -> aiController.addAttachment(att) }
                        },
                        onRemoveAttachment = aiController::removeAttachment,
                        onOpenSettings = { showOpenRouterDialog = true },
                        onClose = {
                            leftPanelOpen = false
                            onUpdatePreferences { it.copy(readerLeftPanelOpen = false) }
                        },
                        enterSends = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
            DesktopReaderLeftPanelShell(
                title = book.title,
                subtitle = panelSubtitle,
                widthDp = readerPanelWidthDp,
                onClose = {
                    leftPanelOpen = false
                    onUpdatePreferences { it.copy(readerLeftPanelOpen = false) }
                },
            ) {
                when (leftTab) {
                    ReaderLeftTab.AI -> {}
                    ReaderLeftTab.TOC -> {
                        val entries = loadedBook?.toc.orEmpty()
                        if (entries.isEmpty()) {
                            val spine = loadedBook?.spine.orEmpty()
                            if (spine.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(t("No table of contents in this EPUB.", "Este EPUB no contiene índice."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                }
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    itemsIndexed(spine) { idx, _ ->
                                        val active = idx == sectionIndex
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (active) Ink.Raised else Color.Transparent)
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable { jumpToTarget(idx, recordReturn = true) }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                t("Section ${idx + 1}", "Sección ${idx + 1}"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (active) Ink.Accent else Ink.Text,
                                                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text("${idx + 1}", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                        }
                                    }
                                }
                            }
                        } else {
                            val activeTocIdx = entries.indexOfFirst { it.section == sectionIndex && it.depth == 0 }
                                .takeIf { it >= 0 }
                                ?: entries.indexOfFirst { it.section == sectionIndex }
                                    .takeIf { it >= 0 }
                                ?: entries.indexOfLast { it.section < sectionIndex }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                itemsIndexed(entries) { idx, item ->
                                    val active = idx == activeTocIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) Ink.Raised else Color.Transparent)
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { jumpToTarget(item.section, anchor = item.fragment, recordReturn = true) }
                                            .padding(
                                                start = (10 + item.depth.coerceAtMost(4) * 14).dp,
                                                end = 10.dp,
                                                top = 8.dp,
                                                bottom = 8.dp,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = item.label.ifBlank { t("Section ${item.section + 1}", "Sección ${item.section + 1}") },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (active) Ink.Accent else Ink.Text,
                                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("${item.section + 1}", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                }
                            }
                        }
                    }

                    ReaderLeftTab.BOOKMARKS, ReaderLeftTab.HIGHLIGHTS -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { toggleBookmark() }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Symbols.Bookmark,
                                null,
                                tint = if (isBookmarked) Ink.Warm else Ink.Accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                if (isBookmarked) {
                                    t("Remove bookmark (ch. ${sectionIndex + 1})", "Quitar marcador (cap. ${sectionIndex + 1})")
                                } else {
                                    t("Bookmark chapter ${sectionIndex + 1}", "Marcar capítulo ${sectionIndex + 1}")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = Ink.Accent,
                            )
                        }
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                        Spacer(Modifier.height(6.dp))
                        if (bookmarks.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(t("No bookmarks yet.", "Todavía no hay marcadores."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                            }
                        } else {
                            LazyColumn {
                                itemsIndexed(bookmarks) { idx, bm ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { jumpToTarget(bm.page, recordReturn = true) }
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Symbols.Bookmark, null, tint = Ink.Warm, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                bm.label.ifBlank { t("Chapter ${bm.page + 1}", "Capítulo ${bm.page + 1}") },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Ink.Text,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                t("Chapter ${bm.page + 1}", "Capítulo ${bm.page + 1}"),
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
                                            Icon(Symbols.Delete, t("Remove", "Eliminar"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                    if (idx < bookmarks.lastIndex) {
                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }
                    }

                    ReaderLeftTab.SEARCH -> {
                        DesktopSearchBar(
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
                                    searching = true
                                    searchJob = scope.launch {
                                        delay(180L)
                                        val found = withContext(Dispatchers.IO) { loaded.search(next) }
                                        searchResults = found
                                        activeSearchIdx = if (found.isNotEmpty()) 0 else -1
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
                        LazyColumn {
                            itemsIndexed(searchResults) { idx, hit ->
                                val selected = idx == activeSearchIdx
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (selected) Ink.Raised.copy(alpha = 0.55f) else Color.Transparent)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            activeSearchIdx = idx
                                            jumpToTarget(hit.section, blockIdx = hit.blockIndex, recordReturn = true)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 9.dp),
                                ) {
                                    Text(
                                        hit.chapterTitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Ink.Accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        hit.snippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Ink.Text,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (idx < searchResults.lastIndex) {
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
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
                                onSelect = { next ->
                                    mode = next
                                    onUpdatePreferences { it.copy(mode = next) }
                                },
                                modes = epubModes,
                            )

                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                            Text(t("Page appearance", "Aspecto de página"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            ReaderPageThemeTray(
                                selected = pageTheme,
                                onSelect = { next ->
                                    pageTheme = next
                                    onUpdatePreferences { it.copy(pageTheme = next) }
                                },
                            )

                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                            Text(t("Typography", "Tipografía"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            // Built-in font family segmented tray
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Ink.Raised, RoundedCornerShape(10.dp))
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                EpubFontFamily.entries.forEach { fam ->
                                    val active = typography.customFontKey == null && typography.fontFamily == fam
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { selectBuiltInFont(fam) }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = fam.label,
                                            fontFamily = fam.composeFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (active) Ink.Accent else Ink.Muted,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            // Custom .ttf fonts section
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        t("Custom fonts (.ttf)", "Fuentes personalizadas (.ttf)"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Ink.Text,
                                    )
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable {
                                                scope.launch {
                                                    val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFontFiles() }
                                                    if (picked.isEmpty()) return@launch
                                                    var lastImported: CustomFontEntry? = null
                                                    var lastError: String? = null
                                                    withContext(Dispatchers.IO) {
                                                        for (f in picked) {
                                                            EpubCustomFonts.importFontFile(
                                                                sourceFile = f,
                                                                fontsDir = fontsDir,
                                                                validator = DesktopCustomFontLoader::validate,
                                                            ).onSuccess { lastImported = it }
                                                                .onFailure { lastError = it.message }
                                                        }
                                                    }
                                                    customFonts = withContext(Dispatchers.IO) { EpubCustomFonts.listCustomFonts(fontsDir) }
                                                    if (lastImported != null) {
                                                        selectCustomFont(lastImported!!)
                                                    } else if (lastError != null) {
                                                        toastMessage = lastError
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Symbols.Add, null, tint = Ink.Accent, modifier = Modifier.size(13.dp))
                                        Text(
                                            t("Add .ttf", "Añadir .ttf"),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Ink.Accent,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                                if (customFonts.isEmpty()) {
                                    Text(
                                        t("Import a .ttf font file to use custom typography.", "Importa un archivo .ttf para usar tu propia tipografía."),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Ink.Muted,
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        customFonts.forEach { entry ->
                                            val active = typography.customFontKey == entry.fileName
                                            val previewFamily = remember(entry.file) { DesktopCustomFontLoader.load(entry.file) }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Ink.Raised)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { selectCustomFont(entry) }
                                                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = entry.displayName,
                                                    fontFamily = previewFamily ?: typography.fontFamily.composeFamily,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (active) Ink.Accent else Ink.Text,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                if (active) {
                                                    Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(14.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                }
                                                IconButton(
                                                    onClick = {
                                                        val wasActive = typography.customFontKey == entry.fileName
                                                        EpubCustomFonts.deleteFont(entry.fileName, fontsDir)
                                                        customFonts = EpubCustomFonts.listCustomFonts(fontsDir)
                                                        if (wasActive) selectBuiltInFont(EpubFontFamily.SERIF)
                                                    },
                                                    modifier = Modifier.size(24.dp),
                                                ) {
                                                    Icon(Symbols.Delete, t("Remove font", "Eliminar fuente"), tint = Ink.Muted, modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        }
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
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp - 1f).coerceAtLeast(13f)) } }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) { Text("A−", style = MaterialTheme.typography.labelMedium, color = Ink.Text) }
                                    ReaderSlimSlider(
                                        value = typography.clampedFontSizeSp,
                                        valueRange = 13f..32f,
                                        onValueChange = { v -> updateTypography { it.copy(fontSizeSp = v) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { updateTypography { it.copy(fontSizeSp = (it.clampedFontSizeSp + 1f).coerceAtMost(32f)) } }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) { Text("A+", style = MaterialTheme.typography.labelMedium, color = Ink.Text) }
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

                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                            Text(t("Progress bar position", "Posición de la barra de progreso"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            ReaderProgressBarPositionPicker(
                                selected = progressBarPosition,
                                onSelect = { next ->
                                    progressBarPosition = next
                                    onUpdatePreferences { it.copy(readerProgressBarPosition = next) }
                                },
                            )

                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                    Text("${(dimming * 100f).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                }
                                ReaderSlimSlider(
                                    value = dimming,
                                    valueRange = 0f..0.65f,
                                    onValueChange = { v ->
                                        dimming = v
                                        onUpdatePreferences { it.copy(pdfDimming = v) }
                                    },
                                )
                            }

                            ReaderFlatSwitchRow(
                                title = t("RTL double-page spreads", "Páginas dobles D→I"),
                                checked = doublePageRtl,
                                onCheckedChange = { v ->
                                    doublePageRtl = v
                                    onUpdatePreferences { it.copy(pdfDoublePageRtl = v) }
                                },
                            )

                            ReaderFlatSwitchRow(
                                title = t("Always-on Mini-HUD", "Mini-HUD siempre visible"),
                                checked = miniHud,
                                onCheckedChange = { v ->
                                    miniHud = v
                                    onUpdatePreferences { it.copy(readerMiniHud = v) }
                                },
                            )

                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                            DesktopActionRow(
                                label = t("Jump to chapter…", "Ir al capítulo…"),
                                icon = Symbols.Forward,
                                onClick = { showJumpDialog = true },
                            )
                        }
                    }
                }
            }
            }
            ResizablePanelDivider(
                currentWidthDp = effectivePanelWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_READER_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_READER_PANEL_DP.toFloat(),
                dragDirection = 1f,
                onWidthPreview = { readerPanelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(readerPanelWidthDp = committed) } },
            )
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
                    val sheetShape = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) RoundedCornerShape(8.dp) else RoundedCornerShape(0.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startInset, end = endInset, top = topInset, bottom = bottomInset),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Surface(
                            color = palette.pageBackground,
                            shape = sheetShape,
                            border = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) BorderStroke(0.5.dp, palette.rule.copy(alpha = 0.6f)) else null,
                            modifier = Modifier
                                .then(if (zoomPreset == ReaderZoomPreset.FIT_WIDTH) Modifier else Modifier.widthIn(max = 780.dp))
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
                        val sheetShape = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) RoundedCornerShape(6.dp) else RoundedCornerShape(0.dp)
                        Surface(
                            color = palette.pageBackground,
                            shape = sheetShape,
                            border = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) BorderStroke(0.5.dp, palette.rule.copy(alpha = 0.65f)) else null,
                            modifier = Modifier
                                .then(if (zoomPreset == ReaderZoomPreset.FIT_WIDTH) Modifier else Modifier.widthIn(max = sheetMaxW))
                                .fillMaxWidth()
                                .fillMaxHeight()
                                .then(if (zoomPreset == ReaderZoomPreset.ACTUAL_100) Modifier.shadow(6.dp, sheetShape) else Modifier),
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

            // Brightness dimming overlay (placed BEFORE chrome overlays so it only dims page content)
            if (dimming > 0.01f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming)))
            }

            // Return pill after following a TOC / Link / Search jump (unified TopEnd matching PDF)
            returnPosition?.let { (retSec, retFrac) ->
                DesktopReaderReturnPill(
                    label = t("Return to ch. ${retSec + 1}", "Volver al cap. ${retSec + 1}"),
                    onReturn = {
                        returnPosition = null
                        jumpToTarget(retSec, fraction = retFrac, recordReturn = false)
                    },
                    onDismiss = { returnPosition = null },
                )
            }

            // Unified progress bar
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
                    onPageCounterClick = { showJumpDialog = true },
                )
            }

            // Optional Always-On Mini-HUD (unified TopStart matching PDF)
            if (miniHud && loadedBook != null) {
                val timeStr = remember(sectionIndex, pageInSection) { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
                val battery = remember { WindowsPlatform.getBatteryPercent() }
                val label = buildString {
                    append("$overallPercent% (${pageInSection + 1}/${pages.size.coerceAtLeast(1)})")
                    append("  ·  ")
                    append(timeStr)
                    if (battery != null) append("  ·  $battery%")
                }
                DesktopReaderMiniHud(
                    label = label,
                    lightBackground = palette.backdrop.luminance() > 0.5f,
                )
            }

            // Unified Toast notification
            toastMessage?.let { msg ->
                DesktopReaderToast(msg)
            }
        }
    }

    if (showJumpDialog && loadedBook != null) {
        var input by remember { mutableStateOf("${sectionIndex + 1}") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text(t("Jump to chapter", "Ir al capítulo")) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    label = { Text(t("Chapter (1–${loadedBook.sectionCount})", "Capítulo (1–${loadedBook.sectionCount})")) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        input.toIntOrNull()?.let { jumpToTarget(it - 1, recordReturn = true) }
                        showJumpDialog = false
                    },
                ) { Text(t("Go", "Ir")) }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) { Text(t("Cancel", "Cancelar")) }
            },
        )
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

    if (showOpenRouterDialog) {
        DesktopOpenRouterConfigDialog(
            config = openRouterConfig,
            onSave = onSaveOpenRouter,
            onClear = onClearOpenRouter,
            onDismiss = { showOpenRouterDialog = false },
            initialModelsOverride = initialOpenRouterModelsOverride,
        )
    }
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
                            fontFamily = typography.resolvedFontFamily,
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
