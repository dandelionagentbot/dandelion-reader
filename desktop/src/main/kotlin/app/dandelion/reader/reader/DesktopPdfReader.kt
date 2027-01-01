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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import app.dandelion.reader.i18n.*
import app.dandelion.reader.tts.ReadAloudController
import app.dandelion.reader.tts.ReadAloudPanel
import app.dandelion.reader.tts.ReadAloudState
import app.dandelion.reader.tts.SupertonicModelManager
import app.dandelion.reader.tts.SupertonicVoice
import app.dandelion.reader.tts.TtsLanguageMode
import app.dandelion.reader.translate.TranslationPanel
import app.dandelion.reader.ui.DesktopActionRow
import app.dandelion.reader.ui.DesktopOpenRouterConfigDialog
import app.dandelion.reader.ui.DrawingColorPicker
import app.dandelion.reader.ui.ExportAnnotationsChoiceDialog
import app.dandelion.reader.ui.HighlighterColorPicker
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.ReaderDrawingBar
import app.dandelion.reader.ui.ResizablePanelDivider
import app.dandelion.reader.ui.Symbols
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ReaderLeftTab(val label: String) {
    TOC("Contents"),
    BOOKMARKS("Bookmarks"),
    HIGHLIGHTS("Highlights"),
    SEARCH("Search"),
    DISPLAY("Display"),
    READ_ALOUD("Read aloud"),
    AI("AI Assistant"),
}

@Composable
internal fun ReaderLeftTab.localizedLabel(): String = when (this) {
    ReaderLeftTab.TOC -> t("Contents", "Índice")
    ReaderLeftTab.BOOKMARKS -> t("Bookmarks", "Marcadores")
    ReaderLeftTab.HIGHLIGHTS -> t("Highlights", "Resaltados")
    ReaderLeftTab.SEARCH -> t("Search", "Buscar")
    ReaderLeftTab.DISPLAY -> t("Display", "Visualización")
    ReaderLeftTab.READ_ALOUD -> t("Read aloud", "Leer en voz alta")
    ReaderLeftTab.AI -> t("AI Assistant", "Asistente IA")
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopPdfReader(
    book: BookEntity,
    pdfFile: File,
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
    ttsModelManager: SupertonicModelManager = remember { SupertonicModelManager(DesktopPaths.defaultAppDataDir().resolve("tts/supertonic3")) },
    initialLeftPanelTab: ReaderLeftTab? = null,
    initialLeftPanelOpen: Boolean? = null,
    initialSearchQuery: String = "",
    initialZoomPreset: ReaderZoomPreset = ReaderZoomPreset.ACTUAL_100,
    initialHoveredHighlightId: String? = null,
    initialEditingCommentHighlightId: String? = null,
    initialSelectedText: String? = null,
    initialTranslateText: String? = null,
    initialTranslateResultOverride: String? = null,
    initialTranslateDetectedLangOverride: String? = null,
    initialDrawingToolActive: Boolean = false,
    initialShowExportDialog: Boolean = false,
    initialExpandHighlighterSpectrum: Boolean = false,
    initialExpandDrawingSpectrum: Boolean = false,
    initialAiStateOverride: ReaderAiState? = null,
    initialReadAloudStateOverride: ReadAloudState? = null,
    initialShowOpenRouterDialog: Boolean = false,
    initialOpenRouterModelsOverride: List<OpenRouterModel>? = null,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }

    var engine by remember(pdfFile) { mutableStateOf<DesktopPdfEngine?>(null) }
    var loadError by remember(pdfFile) { mutableStateOf<String?>(null) }
    var toc by remember(pdfFile) { mutableStateOf<List<TocEntry>>(emptyList()) }
    var bookmarks by remember(book.id) { mutableStateOf(db?.queryBookmarks(book.id).orEmpty()) }
    var highlights by remember(book.id) { mutableStateOf(db?.queryHighlights(book.id).orEmpty()) }
    var drawings by remember(book.id) { mutableStateOf(db?.queryDrawings(book.id).orEmpty()) }

    var mode by remember { mutableStateOf(initialProgress?.mode ?: preferences.mode) }
    var pageTheme by remember { mutableStateOf(preferences.pageTheme) }
    var cropMargins by remember { mutableStateOf(preferences.cropMargins) }
    var dimming by remember { mutableStateOf(preferences.pdfDimming) }
    var highlightColor by remember { mutableStateOf(preferences.pdfHighlightColor) }
    var highlighterToolActive by remember { mutableStateOf(false) }
    var drawingColor by remember { mutableStateOf(preferences.pdfDrawingColor) }
    var drawingStrokeWidth by remember { mutableStateOf(preferences.pdfDrawingStrokeWidth) }
    var drawingToolActive by remember { mutableStateOf(initialDrawingToolActive) }
    var drawingEraserActive by remember { mutableStateOf(false) }
    var translateSourceLang by remember { mutableStateOf(preferences.translateSourceLang) }
    var translateTargetLang by remember { mutableStateOf(preferences.translateTargetLang) }
    var translateText by remember { mutableStateOf<String?>(initialTranslateText) }
    var showExportDialog by remember { mutableStateOf(initialShowExportDialog) }
    var doublePageRtl by remember { mutableStateOf(preferences.pdfDoublePageRtl) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var progressBarPosition by remember { mutableStateOf(preferences.readerProgressBarPosition) }

    var currentPage by remember { mutableStateOf((initialProgress?.page ?: 0).coerceAtLeast(0)) }
    var paperPart by remember { mutableStateOf(PaperReadingLayout.partFromFraction(initialProgress?.offset ?: 0f)) }
    var zoomPreset by remember { mutableStateOf(initialZoomPreset) }
    var customZoom by remember { mutableStateOf(1f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var leftPanelOpen by remember { mutableStateOf(initialLeftPanelOpen ?: preferences.readerLeftPanelOpen) }
    var leftTab by remember { mutableStateOf(initialLeftPanelTab ?: ReaderLeftTab.TOC) }
    var returnPage by remember { mutableStateOf<Int?>(null) }
    var showJumpDialog by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf(initialSearchQuery) }
    var searchResults by remember { mutableStateOf<List<PdfSearchMatch>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var activeSearchIdx by remember { mutableStateOf(-1) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    var selectedText by remember { mutableStateOf<String?>(initialSelectedText) }
    var selectedBounds by remember {
        mutableStateOf<Pair<Int, List<NormalizedRect>>?>(
            if (!initialSelectedText.isNullOrBlank()) {
                ((initialProgress?.page ?: 0).coerceAtLeast(0)) to listOf(NormalizedRect(0.12f, 0.28f, 0.46f, 0.31f))
            } else null,
        )
    }
    var showOpenRouterDialog by remember { mutableStateOf(initialShowOpenRouterDialog) }
    val aiController = remember(book.id, pdfFile) {
        ReaderAiController(
            scope = scope,
            bookTitle = book.title,
            bookAuthor = book.author,
            totalPages = (initialProgress?.pageCount ?: 0).coerceAtLeast(0),
            isEpub = false,
        )
    }
    val liveAiState by aiController.state.collectAsState()
    val aiState = initialAiStateOverride ?: liveAiState
    val readAloudController = remember(book.id, pdfFile, ttsModelManager) {
        ReadAloudController(
            scope = scope,
            modelManager = ttsModelManager,
            audioSink = DesktopAudioSink(),
            totalPagesProvider = { engine?.pageCount ?: (initialProgress?.pageCount ?: 0) },
            pageTextProvider = { pageIdx -> engine?.extractPageTextForReadAloud(pageIdx).orEmpty() },
            onPageOrSectionChanged = { targetPage ->
                val maxP = (engine?.pageCount ?: 1) - 1
                if (targetPage in 0..maxP) {
                    currentPage = targetPage
                    paperPart = 0
                }
            },
            bookLanguageHint = book.language,
            initialVoice = SupertonicVoice.fromStored(preferences.ttsVoice),
            initialLanguageMode = TtsLanguageMode.fromStored(preferences.ttsLanguage),
            initialSpeed = preferences.ttsSpeed,
        )
    }
    val liveReadAloudState by readAloudController.state.collectAsState()
    val readAloudState = initialReadAloudStateOverride ?: liveReadAloudState
    var activeHighlight by remember { mutableStateOf<PdfHighlightEntity?>(null) }
    var hoveredHighlight by remember { mutableStateOf<Pair<PdfHighlightEntity, Rect>?>(null) }
    var pointerOverHighlight by remember { mutableStateOf(false) }
    var pointerOverCommentCard by remember { mutableStateOf(false) }
    var editingCommentHighlight by remember(book.id, initialEditingCommentHighlightId) {
        mutableStateOf(
            initialEditingCommentHighlightId?.let { id ->
                highlights.firstOrNull { it.id == id }
            },
        )
    }
    var canvasCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var toastMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pointerOverHighlight, pointerOverCommentCard, initialHoveredHighlightId) {
        if (!pointerOverHighlight && !pointerOverCommentCard && initialHoveredHighlightId == null) {
            delay(160L)
            if (!pointerOverHighlight && !pointerOverCommentCard) {
                hoveredHighlight = null
            }
        }
    }

    val sessionStartMs = remember(book.id) { System.currentTimeMillis() }
    val sessionStartPage = remember(book.id) { currentPage }
    val visitedPages = remember(book.id) { mutableSetOf(currentPage) }
    var wide by remember { mutableStateOf(false) }
    var lastPageWidthPx by remember { mutableStateOf(0) }
    val isPaperMode = mode == ReadingMode.PAPER
    val paired = mode.isDoublePage || (mode == ReadingMode.BOOK && preferences.pdfDoublePageAutoWide && wide)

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
    LaunchedEffect(engine, currentPage, paperPart, mode, cropMargins, paired, lastPageWidthPx, useLcdText) {
        val eng = engine ?: return@LaunchedEffect
        // Brief yield so the currently visible page(s) claim renderLock first, then
        // pre-render adjacent pages/quadrants at exact display pixel width so page turns are instant.
        delay(40L)
        val prefetchWidth = if (lastPageWidthPx > 0) lastPageWidthPx else 720
        if (mode == ReadingMode.PAPER) {
            val totalSlots = PaperReadingLayout.virtualPageCount(eng.pageCount)
            val curSlot = PaperReadingLayout.virtualSlot(currentPage, paperPart)
            val neighborSlots = listOf(curSlot + 1, curSlot + 2, curSlot - 1)
                .distinct()
                .filter { it in 0 until totalSlots }
            for (slot in neighborSlots) {
                val p = PaperReadingLayout.pdfPageForSlot(slot)
                val part = PaperReadingLayout.partForSlot(slot)
                if (!eng.hasExactCachedBitmapForWidth(p, prefetchWidth, cropMargins, lcdText = useLcdText, part = part)) {
                    runCatching {
                        eng.renderPageForDisplay(p, targetWidthPx = prefetchWidth, cropEnabled = cropMargins, lcdText = useLcdText, part = part)
                    }
                }
            }
        } else {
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
    }

    LaunchedEffect(preferences.keepAwake) {
        WindowsPlatform.setKeepAwake(preferences.keepAwake)
    }

    DisposableEffect(book.id) {
        onDispose {
            readAloudController.dispose()
            aiController.resetContext()
            WindowsPlatform.setKeepAwake(false)
            val eng = engine
            if (eng != null) {
                val now = System.currentTimeMillis()
                val paperOffset = if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(paperPart) else 0f
                val paperDone = if (mode == ReadingMode.PAPER) {
                    PaperReadingLayout.virtualSlot(currentPage, paperPart) >= PaperReadingLayout.virtualPageCount(eng.pageCount) - 1
                } else {
                    currentPage >= eng.pageCount - 1
                }
                onSaveProgress(
                    ReadingProgress(
                        bookId = book.id,
                        page = currentPage.coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0)),
                        pageCount = eng.pageCount,
                        offset = paperOffset,
                        mode = mode,
                        started = true,
                        finished = paperDone,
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

    LaunchedEffect(currentPage, paperPart, mode, engine) {
        val eng = engine ?: return@LaunchedEffect
        visitedPages += currentPage
        val paperOffset = if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(paperPart) else 0f
        val paperDone = if (mode == ReadingMode.PAPER) {
            PaperReadingLayout.virtualSlot(currentPage, paperPart) >= PaperReadingLayout.virtualPageCount(eng.pageCount) - 1
        } else {
            currentPage >= eng.pageCount - 1
        }
        onSaveProgress(
            ReadingProgress(
                bookId = book.id,
                page = currentPage.coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0)),
                pageCount = eng.pageCount,
                offset = paperOffset,
                mode = mode,
                started = true,
                finished = paperDone,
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
    val totalPaperSlots = PaperReadingLayout.virtualPageCount(pageCount)
    val currentPaperSlot = PaperReadingLayout.virtualSlot(currentPage, paperPart).coerceIn(0, (totalPaperSlots - 1).coerceAtLeast(0))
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

    fun jumpToPage(target: Int, part: Int = 0, recordReturn: Boolean = false) {
        if (pageCount <= 0) return
        val clamped = target.coerceIn(0, pageCount - 1)
        if (recordReturn && clamped != currentPage) returnPage = currentPage
        currentPage = clamped
        paperPart = part.coerceIn(0, PaperReadingLayout.PARTS_PER_PAGE - 1)
        selectedText = null
        selectedBounds = null
        activeHighlight = null
    }

    fun jumpToHighlight(hl: PdfHighlightEntity, recordReturn: Boolean = true) {
        val firstRect = PdfHighlightCodec.decodeRects(hl.rectsJson).firstOrNull()
        val part = if (isPaperMode && firstRect != null && eng != null) {
            val base = if (cropMargins) eng.cropFor(hl.page) else PageCrop()
            PaperReadingLayout.bestPartForNormalizedPoint(
                (firstRect.left + firstRect.right) * 0.5f,
                (firstRect.top + firstRect.bottom) * 0.5f,
                base.left,
                base.top,
                base.right,
                base.bottom,
            )
        } else 0
        jumpToPage(hl.page, part = part, recordReturn = recordReturn)
    }

    fun jumpToSearchMatch(match: PdfSearchMatch, recordReturn: Boolean = true) {
        val firstRect = match.bounds.firstOrNull()
        val part = if (isPaperMode && firstRect != null && eng != null) {
            val base = if (cropMargins) eng.cropFor(match.page) else PageCrop()
            PaperReadingLayout.bestPartForNormalizedPoint(
                (firstRect.left + firstRect.right) * 0.5f,
                (firstRect.top + firstRect.bottom) * 0.5f,
                base.left,
                base.top,
                base.right,
                base.bottom,
            )
        } else 0
        jumpToPage(match.page, part = part, recordReturn = recordReturn)
    }

    fun stepPage(delta: Int) {
        if (pageCount <= 0) return
        if (isPaperMode && totalPaperSlots > 0) {
            val nextSlot = (currentPaperSlot + delta).coerceIn(0, totalPaperSlots - 1)
            currentPage = PaperReadingLayout.pdfPageForSlot(nextSlot)
            paperPart = PaperReadingLayout.partForSlot(nextSlot)
        } else if (paired && spreads.isNotEmpty()) {
            val nextSlot = (currentSlot + delta).coerceIn(0, spreads.lastIndex)
            currentPage = spreads[nextSlot].primaryPage
        } else {
            currentPage = (currentPage + delta).coerceIn(0, pageCount - 1)
        }
        selectedText = null
        selectedBounds = null
        activeHighlight = null
        hoveredHighlight = null
        pointerOverHighlight = false
        pointerOverCommentCard = false
    }

    fun saveHighlight(
        page: Int,
        text: String,
        rects: List<NormalizedRect>,
        colorArgb: Int = highlightColor,
        comment: String = "",
    ): PdfHighlightEntity? {
        val merged = mergeHighlightLineRects(rects)
        if (merged.isEmpty()) return null
        val entity = PdfHighlightEntity(
            id = java.util.UUID.randomUUID().toString(),
            bookId = book.id,
            page = page,
            colorArgb = PdfHighlightColors.sanitizeColor(colorArgb),
            text = text.replace(Regex("\\s+"), " ").trim().take(1200),
            comment = comment.trim().take(2000),
            rectsJson = PdfHighlightCodec.encodeRects(merged),
            createdAt = System.currentTimeMillis(),
        )
        if (db != null) {
            db.putHighlight(entity)
            highlights = db.queryHighlights(book.id)
        } else {
            highlights = (highlights + entity).sortedWith(compareBy<PdfHighlightEntity> { it.page }.thenBy { it.createdAt })
        }
        selectedText = null
        selectedBounds = null
        activeHighlight = null
        return entity
    }

    fun recolorHighlight(hl: PdfHighlightEntity, newColorArgb: Int) {
        val clean = PdfHighlightColors.sanitizeColor(newColorArgb)
        if (db != null) {
            db.updateHighlightColor(hl.id, clean)
            highlights = db.queryHighlights(book.id)
        } else {
            highlights = highlights.map { if (it.id == hl.id) it.copy(colorArgb = clean) else it }
        }
        activeHighlight = activeHighlight?.takeIf { it.id == hl.id }?.copy(colorArgb = clean)
        hoveredHighlight = hoveredHighlight?.let { (cur, rect) ->
            if (cur.id == hl.id) cur.copy(colorArgb = clean) to rect else cur to rect
        }
    }

    fun updateHighlightComment(hl: PdfHighlightEntity, newComment: String) {
        val clean = newComment.trim().take(2000)
        if (db != null) {
            db.updateHighlightComment(hl.id, clean)
            highlights = db.queryHighlights(book.id)
        } else {
            highlights = highlights.map { if (it.id == hl.id) it.copy(comment = clean) else it }
        }
        activeHighlight = activeHighlight?.takeIf { it.id == hl.id }?.copy(comment = clean)
        hoveredHighlight = hoveredHighlight?.let { (cur, rect) ->
            when {
                cur.id != hl.id -> cur to rect
                clean.isNotBlank() -> cur.copy(comment = clean) to rect
                else -> null
            }
        }
    }

    fun removeHighlight(hlId: String) {
        if (db != null) {
            db.deleteHighlight(hlId)
            highlights = db.queryHighlights(book.id)
        } else {
            highlights = highlights.filterNot { it.id == hlId }
        }
        if (activeHighlight?.id == hlId) activeHighlight = null
        if (hoveredHighlight?.first?.id == hlId) hoveredHighlight = null
        if (editingCommentHighlight?.id == hlId) editingCommentHighlight = null
    }

    fun saveDrawing(page: Int, points: List<DrawingPoint>) {
        if (points.isEmpty()) return
        val encoded = DrawingCodec.encodePoints(points)
        if (encoded == "[]") return
        val entity = PdfDrawingEntity(
            id = java.util.UUID.randomUUID().toString(),
            bookId = book.id,
            page = page,
            colorArgb = DrawingColors.sanitizeColor(drawingColor),
            strokeWidth = DrawingColors.sanitizeStrokeWidth(drawingStrokeWidth),
            pointsJson = encoded,
            createdAt = System.currentTimeMillis(),
        )
        if (db != null) {
            db.putDrawing(entity)
            drawings = db.queryDrawings(book.id)
        } else {
            drawings = (drawings + entity).sortedWith(compareBy<PdfDrawingEntity> { it.page }.thenBy { it.createdAt })
        }
    }

    fun removeDrawing(drawingId: String) {
        if (db != null) {
            db.deleteDrawing(drawingId)
            drawings = db.queryDrawings(book.id)
        } else {
            drawings = drawings.filterNot { it.id == drawingId }
        }
    }

    fun undoLastDrawing() {
        val target = drawings.lastOrNull { it.page == currentPage } ?: drawings.lastOrNull()
        if (target != null) removeDrawing(target.id)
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
    val isRtlMode = paired && doublePageRtl

    val canvasWDp = with(density) { canvasSize.width.toDp().value }.coerceAtLeast(160f)
    val canvasHDp = with(density) { canvasSize.height.toDp().value }.coerceAtLeast(160f)
    val pagedTopPadDp = if (progressBarPosition == ReaderProgressBarPosition.TOP) 74f else 22f
    val pagedBotPadDp = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 76f else 22f
    val pagedStartPadDp = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 68f else 32f
    val pagedEndPadDp = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 68f else 32f

    fun fitZoomFor(preset: ReaderZoomPreset): Float {
        if (preset == ReaderZoomPreset.ACTUAL_100) return 1f
        if (preset == ReaderZoomPreset.CUSTOM) return customZoom
        if (eng == null || canvasSize.width <= 0 || canvasSize.height <= 0) return 1f
        return if (mode == ReadingMode.CONTINUOUS) {
            val sz = eng.effectivePageSize(currentPage, cropMargins)
            val aspect = sz.width / sz.height.coerceAtLeast(1f)
            val baseW = 820f
            val baseH = baseW / aspect.coerceAtLeast(0.1f)
            computeFitZoom(preset, canvasWDp, canvasHDp, baseW, baseH)
        } else if (isPaperMode) {
            val comfortW = (canvasWDp - pagedStartPadDp - pagedEndPadDp).coerceAtLeast(160f)
            val comfortH = (canvasHDp - pagedTopPadDp - pagedBotPadDp).coerceAtLeast(240f)
            val sz = eng.effectivePageSize(currentPage, cropMargins, paperPart)
            val aspect = sz.width / sz.height.coerceAtLeast(1f)
            val bH = min(comfortH, comfortW / aspect)
            val bW = bH * aspect
            computeFitZoom(preset, canvasWDp, canvasHDp, bW, bH)
        } else {
            val spread = spreads.getOrNull(currentSlot) ?: DoublePageSpread(listOf(currentPage))
            val comfortW = (canvasWDp - pagedStartPadDp - pagedEndPadDp).coerceAtLeast(160f)
            val comfortH = (canvasHDp - pagedTopPadDp - pagedBotPadDp).coerceAtLeast(240f)
            val gapW = if (spread.pageIndices.size == 2) 10f else 0f
            val perPageW = if (spread.pageIndices.size == 2) (comfortW - gapW) / 2f else comfortW
            var sumBaseW = 0f
            var maxBaseH = 0f
            for (p in spread.pageIndices) {
                val sz = eng.effectivePageSize(p, cropMargins)
                val aspect = sz.width / sz.height.coerceAtLeast(1f)
                val bH = min(comfortH, perPageW / aspect)
                sumBaseW += bH * aspect
                maxBaseH = max(maxBaseH, bH)
            }
            computeFitZoom(preset, canvasWDp, canvasHDp, sumBaseW, maxBaseH, fixedGapW = gapW)
        }
    }

    val effectiveZoom = when (zoomPreset) {
        ReaderZoomPreset.ACTUAL_100 -> 1f
        ReaderZoomPreset.FIT_WIDTH -> fitZoomFor(ReaderZoomPreset.FIT_WIDTH)
        ReaderZoomPreset.FIT_HEIGHT -> fitZoomFor(ReaderZoomPreset.FIT_HEIGHT)
        ReaderZoomPreset.CUSTOM -> customZoom
    }

    fun setCustomZoom(target: Float) {
        customZoom = target.coerceIn(0.25f, 6.0f)
        zoomPreset = ReaderZoomPreset.CUSTOM
    }

    fun cycleZoomPreset() {
        val next = nextZoomPreset(zoomPreset)
        zoomPreset = next
        val nextZoom = fitZoomFor(next)
        if (next == ReaderZoomPreset.ACTUAL_100) customZoom = 1f
        toastMessage = next.toastLabel(nextZoom)
    }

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

        val textInputActive = showOpenRouterDialog || editingCommentHighlight != null || showJumpDialog || translateText != null || showExportDialog ||
            (leftPanelOpen && (leftTab == ReaderLeftTab.AI || leftTab == ReaderLeftTab.SEARCH))
        Box(modifier = Modifier.fillMaxSize()) {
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
                    ev.isCtrlPressed && ev.key == Key.H && !selectedText.isNullOrBlank() && selectedBounds != null -> {
                        val (pg, rects) = selectedBounds!!
                        saveHighlight(pg, selectedText!!, rects)
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.C && !selectedText.isNullOrBlank() && !textInputActive -> {
                        clipboard.setText(AnnotatedString(selectedText!!))
                        toastMessage = tr("Copied selection", "Selección copiada")
                        true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> {
                        setCustomZoom(effectiveZoom + 0.15f); true
                    }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> {
                        setCustomZoom(effectiveZoom - 0.15f); true
                    }
                    ev.isCtrlPressed && ev.key == Key.Zero -> {
                        zoomPreset = ReaderZoomPreset.ACTUAL_100
                        customZoom = 1f
                        true
                    }
                    ev.key == Key.F11 -> {
                        onToggleFullscreen(); true
                    }
                    ev.key == Key.Escape -> {
                        if (showOpenRouterDialog) {
                            showOpenRouterDialog = false
                        } else if (showExportDialog) {
                            showExportDialog = false
                        } else if (translateText != null) {
                            translateText = null
                        } else if (editingCommentHighlight != null) {
                            editingCommentHighlight = null
                        } else if (drawingToolActive) {
                            drawingToolActive = false
                            drawingEraserActive = false
                        } else if (selectedText != null || activeHighlight != null || hoveredHighlight != null) {
                            selectedText = null; selectedBounds = null; activeHighlight = null; hoveredHighlight = null
                        } else {
                            onClose()
                        }
                        true
                    }
                    textInputActive -> false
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
        // Left Column Tool Strip (unified across PDF & EPUB readers)
        // =====================================================================
        Surface(
            color = Ink.Surface,
            modifier = Modifier.width(56.dp).fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ReaderRailIconButton(Symbols.Back, t("Back to library (Esc)", "Volver a la biblioteca (Esc)"), onClick = onClose)
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp), color = Ink.Line)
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
                    icon = Symbols.HighlightsList,
                    tooltip = t("Highlights", "Resaltados"),
                    active = leftPanelOpen && leftTab == ReaderLeftTab.HIGHLIGHTS,
                    onClick = { toggleLeftTab(ReaderLeftTab.HIGHLIGHTS) },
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
                // Read Aloud (Supertonic 3) button — always shown on desktop left sidebar
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (leftPanelOpen && leftTab == ReaderLeftTab.READ_ALOUD) Ink.Raised else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { toggleLeftTab(ReaderLeftTab.READ_ALOUD) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Symbols.ReadAloud,
                        contentDescription = t("Read aloud", "Leer en voz alta"),
                        tint = if (leftPanelOpen && leftTab == ReaderLeftTab.READ_ALOUD || readAloudState.isActive) Ink.Accent else Ink.Muted,
                        modifier = Modifier.size(19.dp),
                    )
                    if (readAloudState.isActive) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Ink.Accent)
                                .border(0.6.dp, Ink.Surface, CircleShape),
                        )
                    }
                }
                // AI Assistant conversation button — always shown on desktop left sidebar
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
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
                                .padding(4.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Ink.Accent)
                                .border(0.6.dp, Ink.Surface, CircleShape),
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp), color = Ink.Line)

                // Fixed, always-shown Highlighter & Drawing Pen tools
                DesktopReaderAnnotationRailButtons(
                    highlighterActive = highlighterToolActive,
                    highlightColorArgb = highlightColor,
                    onToggleHighlighter = {
                        highlighterToolActive = !highlighterToolActive
                        if (highlighterToolActive) {
                            drawingToolActive = false
                            drawingEraserActive = false
                        }
                        toastMessage = if (highlighterToolActive) {
                            tr("Highlighter pen: On (drag text to highlight)", "Resaltador: Activado (arrastra texto para resaltar)")
                        } else {
                            tr("Highlighter pen: Off", "Resaltador: Desactivado")
                        }
                    },
                    drawingActive = drawingToolActive,
                    drawingColorArgb = drawingColor,
                    onToggleDrawing = {
                        drawingToolActive = !drawingToolActive
                        drawingEraserActive = false
                        if (drawingToolActive) {
                            highlighterToolActive = false
                            selectedText = null
                            selectedBounds = null
                            activeHighlight = null
                        }
                        toastMessage = if (drawingToolActive) {
                            tr("Draw mode: On", "Modo dibujo: Activado")
                        } else {
                            tr("Draw mode: Off", "Modo dibujo: Desactivado")
                        }
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp), color = Ink.Line)

                // Quick mode cycle
                val modeIcon = when (mode) {
                    ReadingMode.CONTINUOUS -> Symbols.Continuous
                    ReadingMode.PAPER -> Symbols.Paper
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

                // Zoom controls (click % to cycle 100% -> Fit Width -> Fit Height) & File actions
                ReaderRailZoomControls(
                    zoom = effectiveZoom,
                    preset = zoomPreset,
                    onCyclePreset = ::cycleZoomPreset,
                    onZoomIn = { setCustomZoom(effectiveZoom + 0.15f) },
                    onZoomOut = { setCustomZoom(effectiveZoom - 0.15f) },
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                ReaderRailIconButton(
                    Symbols.Export,
                    t("Export PDF (annotated or raw)", "Exportar PDF (con anotaciones u original)"),
                    onClick = { showExportDialog = true },
                )
            }
        }
        VerticalDivider(color = Ink.Line)

        // =====================================================================
        // Docked Left Panel (TOC / Bookmarks / Highlights / Search / Display / AI) — resizable
        // =====================================================================
        if (leftPanelOpen) {
            var leftPanelWidthDp by remember(preferences.readerPanelWidthDp) {
                mutableStateOf(preferences.effectiveReaderPanelWidthDp.toFloat())
            }
            val effectivePanelWidthDp = if (leftTab == ReaderLeftTab.AI) max(leftPanelWidthDp, 384f) else leftPanelWidthDp
            if (leftTab == ReaderLeftTab.AI) {
                Surface(
                    color = Ink.Surface,
                    modifier = Modifier.width(effectivePanelWidthDp.dp).fillMaxHeight(),
                ) {
                    ReaderAiConversationPanel(
                        state = aiState,
                        config = openRouterConfig,
                        bookTitle = book.title,
                        currentPageZeroBased = currentPage,
                        totalPages = pageCount,
                        isEpub = false,
                        onDraftChange = aiController::updateDraft,
                        onSend = { aiController.send(openRouterConfig, currentPageOneBased = currentPage + 1, totalPagesOverride = pageCount) },
                        onStop = aiController::stop,
                        onResetContext = aiController::resetContext,
                        onAttachPages = { pages ->
                            DesktopReaderPageExtractor.extractPdfPages(pdfFile, pages)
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
                subtitle = leftTab.localizedLabel() + if (pageCount > 0) {
                    if (isPaperMode) {
                        " · ${t("Part ${currentPaperSlot + 1} / $totalPaperSlots", "Parte ${currentPaperSlot + 1} / $totalPaperSlots")}"
                    } else {
                        " · ${t("Page ${currentPage + 1} / $pageCount", "Página ${currentPage + 1} / $pageCount")}"
                    }
                } else "",
                widthDp = leftPanelWidthDp,
                onClose = {
                    leftPanelOpen = false
                    onUpdatePreferences { it.copy(readerLeftPanelOpen = false) }
                },
            ) {

                    when (leftTab) {
                        ReaderLeftTab.AI -> {}
                        ReaderLeftTab.READ_ALOUD -> {
                            ReadAloudPanel(
                                state = readAloudState,
                                isEpub = false,
                                currentVisiblePageOrSection = currentPage,
                                totalPagesOrSections = pageCount,
                                onStartDownload = readAloudController::startDownload,
                                onCancelDownload = readAloudController::cancelDownload,
                                onDeleteModel = readAloudController::deleteModel,
                                onTogglePlayPause = { readAloudController.togglePlayPause(currentPage) },
                                onStop = readAloudController::stop,
                                onSkipPrevious = { readAloudController.skipPrevious(currentPage) },
                                onSkipNext = { readAloudController.skipNext(currentPage) },
                                onSelectVoice = { v ->
                                    readAloudController.setVoice(v)
                                    onUpdatePreferences { it.copy(ttsVoice = v.id) }
                                },
                                onSelectLanguage = { lm ->
                                    readAloudController.setLanguageMode(lm)
                                    onUpdatePreferences { it.copy(ttsLanguage = lm.code) }
                                },
                                onSpeedChange = { sp ->
                                    readAloudController.setSpeed(sp)
                                    onUpdatePreferences { it.copy(ttsSpeed = sp) }
                                },
                                compact = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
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
                                        t("Remove bookmark (p. ${currentPage + 1})", "Quitar marcador (pág. ${currentPage + 1})")
                                    } else {
                                        t("Bookmark page ${currentPage + 1}", "Marcar página ${currentPage + 1}")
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
                                                .clickable { jumpToPage(bm.page, recordReturn = true) }
                                                .padding(vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Symbols.Bookmark, null, tint = Ink.Warm, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(10.dp))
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
                                        if (idx < bookmarks.lastIndex) {
                                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                                        }
                                    }
                                }
                            }
                        }

                        ReaderLeftTab.HIGHLIGHTS -> {
                            if (highlights.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        t(
                                            "No highlights yet. Drag across text and click Highlight, or turn on Highlighter pen.",
                                            "Todavía no hay resaltados. Arrastra sobre el texto y pulsa Resaltar, o activa el resaltador.",
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Ink.Muted,
                                    )
                                }
                            } else {
                                LazyColumn {
                                    itemsIndexed(highlights, key = { _, it -> it.id }) { idx, hl ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable { jumpToHighlight(hl, recordReturn = true) }
                                                .padding(vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(3.dp)
                                                    .height(34.dp)
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(Color(PdfHighlightColors.sanitizeColor(hl.colorArgb))),
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    hl.text.ifBlank { t("Highlighted passage", "Pasaje resaltado") },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Ink.Text,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (hl.comment.isNotBlank()) {
                                                    Spacer(Modifier.height(3.dp))
                                                    Row(
                                                        verticalAlignment = Alignment.Top,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        Icon(
                                                            Symbols.Comment,
                                                            null,
                                                            tint = Ink.Accent,
                                                            modifier = Modifier.padding(top = 2.dp).size(11.dp),
                                                        )
                                                        Text(
                                                            hl.comment,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = Ink.Text.copy(alpha = 0.85f),
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                                Text(
                                                    t("Page ${hl.page + 1}", "Página ${hl.page + 1}"),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Ink.Muted,
                                                )
                                            }
                                            IconButton(
                                                onClick = { editingCommentHighlight = hl },
                                                modifier = Modifier.size(26.dp),
                                            ) {
                                                Icon(
                                                    Symbols.Comment,
                                                    if (hl.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                                                    tint = if (hl.comment.isNotBlank()) Ink.Accent else Ink.Muted,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                            IconButton(
                                                onClick = { removeHighlight(hl.id) },
                                                modifier = Modifier.size(26.dp),
                                            ) {
                                                Icon(Symbols.Delete, t("Remove", "Eliminar"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                                            }
                                        }
                                        if (idx < highlights.lastIndex) {
                                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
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
                            LazyColumn {
                                itemsIndexed(searchResults) { idx, match ->
                                    val selected = idx == activeSearchIdx
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (selected) Ink.Raised.copy(alpha = 0.55f) else Color.Transparent)
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable {
                                                activeSearchIdx = idx
                                                jumpToSearchMatch(match, recordReturn = true)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 9.dp),
                                    ) {
                                        Text(t("Page ${match.page + 1}", "Página ${match.page + 1}"), style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                                        Spacer(Modifier.height(2.dp))
                                        Text(match.snippet, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (idx < searchResults.lastIndex) {
                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }

                        ReaderLeftTab.DISPLAY -> {
                            val defaultSubTab = if (initialExpandHighlighterSpectrum || initialExpandDrawingSpectrum || initialDrawingToolActive) "tools" else "display"
                            var displaySubTab by remember(book.id, defaultSubTab) { mutableStateOf(defaultSubTab) }
                            Column(modifier = Modifier.fillMaxSize()) {
                                ReaderQuickUnderlineTabs(
                                    tabs = listOf(
                                        "display" to t("Display", "Vista"),
                                        "tools" to t("Tools", "Herramientas"),
                                    ),
                                    selectedKey = displaySubTab,
                                    onSelect = { displaySubTab = it },
                                )
                                Spacer(Modifier.height(14.dp))
                                Column(
                                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    if (displaySubTab == "display") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ReaderSettingsSectionHeader(t("Reading mode", "Modo de lectura"))
                                            ReaderModeSegmentedGrid(
                                                selected = mode,
                                                onSelect = { m ->
                                                    mode = m
                                                    onUpdatePreferences { it.copy(mode = m) }
                                                },
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            ReaderSettingsSectionHeader(t("Page appearance", "Aspecto de página"))
                                            ReaderPageThemeTray(
                                                selected = pageTheme,
                                                onSelect = { pt ->
                                                    pageTheme = pt
                                                    onUpdatePreferences { it.copy(pageTheme = pt) }
                                                },
                                            )
                                            ReaderDimmingControlRow(
                                                dimming = dimming,
                                                onDimmingChange = {
                                                    dimming = it
                                                    onUpdatePreferences { p -> p.copy(pdfDimming = it) }
                                                },
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            ReaderSettingsSectionHeader(t("Comfort", "Lectura"))
                                            Spacer(Modifier.height(4.dp))
                                            ReaderFlatSwitchRow(
                                                title = t("Crop white margins", "Recortar márgenes blancos"),
                                                checked = cropMargins,
                                                onCheckedChange = {
                                                    cropMargins = it
                                                    onUpdatePreferences { p -> p.copy(cropMargins = it) }
                                                },
                                            )
                                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.25f), thickness = 0.5.dp)
                                            ReaderFlatSwitchRow(
                                                title = t("RTL double-page spreads", "Páginas dobles D→I"),
                                                checked = doublePageRtl,
                                                onCheckedChange = {
                                                    doublePageRtl = it
                                                    onUpdatePreferences { p -> p.copy(pdfDoublePageRtl = it) }
                                                },
                                            )
                                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.25f), thickness = 0.5.dp)
                                            ReaderFlatSwitchRow(
                                                title = t("Always-on Mini-HUD", "Mini-HUD siempre visible"),
                                                checked = miniHud,
                                                onCheckedChange = {
                                                    miniHud = it
                                                    onUpdatePreferences { p -> p.copy(readerMiniHud = it) }
                                                },
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        DesktopActionRow(
                                            label = t("Jump to page…", "Ir a la página…"),
                                            icon = Symbols.Forward,
                                            onClick = { showJumpDialog = true },
                                        )
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                            ReaderSettingsSectionHeader(t("Annotations", "Anotaciones"))
                                            HighlighterColorPicker(
                                                selectedArgb = highlightColor,
                                                onColorSelected = { argb ->
                                                    highlightColor = argb
                                                    onUpdatePreferences { it.copy(pdfHighlightColor = argb) }
                                                },
                                                title = t("Highlighter", "Resaltador"),
                                                paletteHeight = 92.dp,
                                                compact = true,
                                                initialExpanded = initialExpandHighlighterSpectrum,
                                            )
                                            DrawingColorPicker(
                                                selectedArgb = drawingColor,
                                                onColorSelected = { argb ->
                                                    drawingColor = argb
                                                    onUpdatePreferences { it.copy(pdfDrawingColor = argb) }
                                                },
                                                title = t("Drawing pen", "Lápiz de dibujo"),
                                                paletteHeight = 92.dp,
                                                compact = true,
                                                initialExpanded = initialExpandDrawingSpectrum,
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ReaderSettingsSectionHeader(t("Progress bar", "Barra de progreso"))
                                            ReaderProgressBarPositionPicker(
                                                selected = progressBarPosition,
                                                onSelect = { pos ->
                                                    progressBarPosition = pos
                                                    onUpdatePreferences { it.copy(readerProgressBarPosition = pos) }
                                                },
                                            )
                                        }
                                    }
                                }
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
                onWidthPreview = { leftPanelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(readerPanelWidthDp = committed) } },
            )
        }

        // =====================================================================
        // Main Reading Canvas
        // =====================================================================
        val hasSelection = !selectedText.isNullOrBlank() || selectedBounds != null || activeHighlight != null
        val clearSelection: () -> Unit = {
            selectedText = null
            selectedBounds = null
            activeHighlight = null
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onGloballyPositioned { canvasCoords = it }
                .onSizeChanged {
                    canvasSize = it
                    wide = it.width > it.height
                }
                .background(backdrop)
                .pointerInput(Unit) {
                    detectTapGestures {
                        if (selectedText != null || selectedBounds != null || activeHighlight != null || hoveredHighlight != null) {
                            selectedText = null
                            selectedBounds = null
                            activeHighlight = null
                            hoveredHighlight = null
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
                    val contStartPad = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) {
                        if (progressBarPosition == ReaderProgressBarPosition.LEFT) 68.dp else 36.dp
                    } else 0.dp
                    val contEndPad = if (zoomPreset == ReaderZoomPreset.ACTUAL_100) {
                        if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 68.dp else 36.dp
                    } else 0.dp

                    LaunchedEffect(zoomPreset) {
                        if (zoomPreset != ReaderZoomPreset.CUSTOM) {
                            contHScroll.scrollTo(0)
                        }
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { contViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = effectiveZoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.25f, 6.0f)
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
                                    setCustomZoom(newZoom)
                                }
                                change.consume()
                            },
                    ) {
                        val pageWidthDp = (820f * effectiveZoom).dp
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
                                        paperPart = -1,
                                        pageTheme = pageTheme,
                                        cropMargins = cropMargins,
                                        maxWidthDp = pageWidthDp,
                                        onWidthMeasured = { w -> if (w > 0) lastPageWidthPx = w },
                                        hasSelection = hasSelection,
                                        onClearSelection = clearSelection,
                                        highlights = highlights.filter { it.page == p },
                                        drawings = drawings.filter { it.page == p },
                                        highlighterToolActive = highlighterToolActive,
                                        activeHighlightColorArgb = highlightColor,
                                        drawingToolActive = drawingToolActive,
                                        drawingEraserActive = drawingEraserActive,
                                        drawingColorArgb = drawingColor,
                                        drawingStrokeWidth = drawingStrokeWidth,
                                        onDrawingStrokeFinished = { pts -> saveDrawing(p, pts) },
                                        onEraseDrawingStroke = { drId -> removeDrawing(drId) },
                                        onHighlightDragFinished = { text, rects -> saveHighlight(p, text, rects) },
                                        onHighlightClicked = { hl ->
                                            selectedText = null
                                            selectedBounds = null
                                            hoveredHighlight = null
                                            activeHighlight = hl
                                        },
                                        canvasCoords = canvasCoords,
                                        initialHoveredHighlightId = initialHoveredHighlightId,
                                        onHighlightHovered = { hl, rect ->
                                            pointerOverHighlight = true
                                            hoveredHighlight = hl to rect
                                        },
                                        onHighlightHoverExited = { hlId ->
                                            if (hoveredHighlight?.first?.id == hlId) {
                                                pointerOverHighlight = false
                                            }
                                        },
                                        searchMatches = searchResults.filter { it.page == p },
                                        activeMatch = searchResults.getOrNull(activeSearchIdx)?.takeIf { it.page == p },
                                        selectedRects = selectedBounds?.takeIf { it.first == p }?.second.orEmpty(),
                                        onTextSelected = { text, rects ->
                                            activeHighlight = null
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
                    val orderedPages = if (isPaperMode) {
                        listOf(currentPage)
                    } else if (spread.pageIndices.size == 2 && isRtlMode) {
                        spread.pageIndices.asReversed()
                    } else {
                        spread.pageIndices
                    }
                    val activePaperPart = if (isPaperMode) paperPart else -1
                    val pagedHScroll = rememberScrollState()
                    val pagedVScroll = rememberScrollState()
                    var pagedViewportSize by remember { mutableStateOf(IntSize.Zero) }
                    var pagedContentSize by remember { mutableStateOf(IntSize.Zero) }
                    var pendingZoomScroll by remember { mutableStateOf<Triple<Int, Int, IntSize>?>(null) }

                    LaunchedEffect(currentSlot, paperPart, mode, zoomPreset) {
                        if (zoomPreset != ReaderZoomPreset.CUSTOM) {
                            pagedHScroll.scrollTo(0)
                            pagedVScroll.scrollTo(0)
                        }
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

                    val pagedTopPad = pagedTopPadDp.dp
                    val pagedBotPad = pagedBotPadDp.dp
                    val pagedStartPad = pagedStartPadDp.dp
                    val pagedEndPad = pagedEndPadDp.dp
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { pagedViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = effectiveZoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.25f, 6.0f)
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
                                    setCustomZoom(newZoom)
                                }
                                change.consume()
                            },
                    ) {
                        val comfortW = (maxWidth - pagedStartPad - pagedEndPad).coerceAtLeast(160.dp)
                        val comfortH = (maxHeight - pagedTopPad - pagedBotPad).coerceAtLeast(240.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (zoomPreset == ReaderZoomPreset.ACTUAL_100) {
                                        Modifier.padding(start = pagedStartPad, end = pagedEndPad, top = pagedTopPad, bottom = pagedBotPad)
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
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
                                        val size = eng.effectivePageSize(p, cropMargins, activePaperPart)
                                        val aspect = size.width / size.height.coerceAtLeast(1f)
                                        val perPageMaxW = if (orderedPages.size == 2) (comfortW - 10.dp) / 2f else comfortW
                                        val fitH = min(comfortH.value, perPageMaxW.value / aspect) * effectiveZoom
                                        val fitW = fitH * aspect
                                        PdfPageSurface(
                                            engine = eng,
                                            pageIndex = p,
                                            paperPart = activePaperPart,
                                            pageTheme = pageTheme,
                                            cropMargins = cropMargins,
                                            maxWidthDp = fitW.dp,
                                            onWidthMeasured = { w -> if (w > 0) lastPageWidthPx = w },
                                            onEdgeClick = if (preferences.pdfTapZones) { right -> stepPage(if (right != isRtlMode) 1 else -1) } else null,
                                            hasSelection = hasSelection,
                                            onClearSelection = clearSelection,
                                            highlights = highlights.filter { it.page == p },
                                            drawings = drawings.filter { it.page == p },
                                            highlighterToolActive = highlighterToolActive,
                                            activeHighlightColorArgb = highlightColor,
                                            drawingToolActive = drawingToolActive,
                                            drawingEraserActive = drawingEraserActive,
                                            drawingColorArgb = drawingColor,
                                            drawingStrokeWidth = drawingStrokeWidth,
                                            onDrawingStrokeFinished = { pts -> saveDrawing(p, pts) },
                                            onEraseDrawingStroke = { drId -> removeDrawing(drId) },
                                            onHighlightDragFinished = { text, rects -> saveHighlight(p, text, rects) },
                                            onHighlightClicked = { hl ->
                                                selectedText = null
                                                selectedBounds = null
                                                hoveredHighlight = null
                                                activeHighlight = hl
                                            },
                                            canvasCoords = canvasCoords,
                                            initialHoveredHighlightId = initialHoveredHighlightId,
                                            onHighlightHovered = { hl, rect ->
                                                pointerOverHighlight = true
                                                hoveredHighlight = hl to rect
                                            },
                                            onHighlightHoverExited = { hlId ->
                                                if (hoveredHighlight?.first?.id == hlId) {
                                                    pointerOverHighlight = false
                                                }
                                            },
                                            searchMatches = searchResults.filter { it.page == p },
                                            activeMatch = searchResults.getOrNull(activeSearchIdx)?.takeIf { it.page == p },
                                            selectedRects = selectedBounds?.takeIf { it.first == p }?.second.orEmpty(),
                                            onTextSelected = { text, rects ->
                                                activeHighlight = null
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
                DesktopReaderReturnPill(
                    label = t("Return to p. ${returnPage!! + 1}", "Volver a la pág. ${returnPage!! + 1}"),
                    onReturn = {
                        val target = returnPage!!
                        returnPage = null
                        jumpToPage(target)
                    },
                    onDismiss = { returnPage = null },
                )
            }

            // Minimal floating drawing toolbar shown only while Drawing Mode is active
            if (drawingToolActive) {
                ReaderDrawingBar(
                    colorArgb = drawingColor,
                    strokeWidth = drawingStrokeWidth,
                    eraserActive = drawingEraserActive,
                    canUndo = drawings.isNotEmpty(),
                    onSelectPen = { drawingEraserActive = false },
                    onSelectEraser = { drawingEraserActive = true },
                    onSelectColor = { argb ->
                        drawingColor = argb
                        onUpdatePreferences { it.copy(pdfDrawingColor = argb) }
                    },
                    onSelectStrokeWidth = { w ->
                        drawingStrokeWidth = w
                        onUpdatePreferences { it.copy(pdfDrawingStrokeWidth = w) }
                    },
                    onUndo = { undoLastDrawing() },
                    onDone = {
                        drawingToolActive = false
                        drawingEraserActive = false
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (progressBarPosition == ReaderProgressBarPosition.TOP) 68.dp else 14.dp),
                )
            }

            // Selected text action bar (Highlight + Comment + Translate + Copy + Close | Ask AI)
            if (!selectedText.isNullOrBlank() && selectedBounds != null) {
                val (selPage, selRects) = selectedBounds!!
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Ink.Surface,
                    border = BorderStroke(0.75.dp, Ink.Accent.copy(alpha = 0.5f)),
                    shadowElevation = 6.dp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            selectedText!!.take(44) + if (selectedText!!.length > 44) "…" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Text,
                        )
                        TextButton(
                            onClick = { saveHighlight(selPage, selectedText!!, selRects) },
                        ) {
                            Box(
                                Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(Color(PdfHighlightColors.sanitizeColor(highlightColor)))
                                    .border(0.75.dp, Ink.Text.copy(alpha = 0.45f), CircleShape),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(t("Highlight", "Resaltar"))
                        }
                        TextButton(
                            onClick = {
                                val created = saveHighlight(selPage, selectedText!!, selRects)
                                if (created != null) {
                                    editingCommentHighlight = created
                                }
                            },
                        ) {
                            Icon(Symbols.Comment, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("Comment", "Comentar"))
                        }
                        TextButton(
                            onClick = {
                                val query = selectedText!!.replace(Regex("\\s+"), " ").trim()
                                selectedText = null
                                selectedBounds = null
                                if (query.isNotEmpty()) translateText = query
                            },
                        ) {
                            Icon(Symbols.Translate, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(t("Translate", "Traducir"))
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(selectedText!!))
                                toastMessage = tr("Copied to clipboard", "Copiado al portapapeles")
                                selectedText = null
                                selectedBounds = null
                            },
                            modifier = Modifier.size(30.dp).pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(Symbols.Copy, t("Copy", "Copiar"), tint = Ink.Accent, modifier = Modifier.size(15.dp))
                        }
                        Box(
                            modifier = Modifier
                                .width(0.75.dp)
                                .height(20.dp)
                                .background(Ink.Line.copy(alpha = 0.7f)),
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    val text = selectedText.orEmpty()
                                    val pg = selPage
                                    selectedText = null
                                    selectedBounds = null
                                    aiController.seedFromSelection(text, pageOneBased = pg + 1)
                                    leftPanelOpen = true
                                    leftTab = ReaderLeftTab.AI
                                    onUpdatePreferences { it.copy(readerLeftPanelOpen = true) }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Symbols.Sparkle, null, tint = Ink.Accent, modifier = Modifier.size(14.dp))
                            Text(
                                t("Ask AI", "Preguntar IA"),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = Ink.Accent,
                                maxLines = 1,
                            )
                        }
                        IconButton(
                            onClick = { selectedText = null; selectedBounds = null },
                            modifier = Modifier.size(28.dp).pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(Symbols.Close, t("Clear selection", "Quitar selección"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            // Existing highlight action pill (recolor, copy, or remove)
            activeHighlight?.let { hl ->
                val cleanHlColor = PdfHighlightColors.sanitizeColor(hl.colorArgb)
                val cleanPaletteColor = PdfHighlightColors.sanitizeColor(highlightColor)
                val swatchColors = remember(cleanPaletteColor) {
                    val base = PdfHighlightColors.PRESETS.map { it.argb }
                    if (cleanPaletteColor in base) base else listOf(cleanPaletteColor) + base.take(5)
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Ink.Surface,
                    border = BorderStroke(0.75.dp, Ink.Line),
                    shadowElevation = 4.dp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        swatchColors.forEach { argb ->
                            val active = argb == cleanHlColor
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(if (active) 2.dp else 0.8.dp, if (active) Ink.Text else Color.Black.copy(alpha = 0.25f), CircleShape)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { recolorHighlight(hl, argb) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (active) {
                                    Icon(Symbols.Check, null, tint = Color(0xFF121416), modifier = Modifier.size(11.dp))
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                activeHighlight = null
                                editingCommentHighlight = hl
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Symbols.Comment,
                                if (hl.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                                tint = if (hl.comment.isNotBlank()) Ink.Accent else Ink.Text,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        if (hl.text.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(hl.text))
                                    toastMessage = tr("Copied to clipboard", "Copiado al portapapeles")
                                    activeHighlight = null
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Symbols.Copy, t("Copy", "Copiar"), tint = Ink.Accent, modifier = Modifier.size(15.dp))
                            }
                        }
                        IconButton(
                            onClick = { removeHighlight(hl.id) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Symbols.Delete, t("Remove highlight", "Eliminar resaltado"), tint = Ink.Error, modifier = Modifier.size(15.dp))
                        }
                        IconButton(
                            onClick = { activeHighlight = null },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            // Editorial hover dialogue box revealing the highlight's comment when hovering on Desktop
            val activeHover = hoveredHighlight
            if (activeHover != null && activeHover.first.comment.isNotBlank() &&
                editingCommentHighlight == null && activeHighlight == null && selectedText == null
            ) {
                DesktopHighlightCommentDialogCard(
                    highlight = activeHover.first,
                    anchorRect = activeHover.second,
                    canvasSize = canvasSize,
                    topClearancePx = with(density) {
                        if (progressBarPosition == ReaderProgressBarPosition.TOP) 68.dp.roundToPx() else 16.dp.roundToPx()
                    },
                    bottomClearancePx = with(density) {
                        if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 68.dp.roundToPx() else 16.dp.roundToPx()
                    },
                    onPointerEnter = { pointerOverCommentCard = true },
                    onPointerExit = { pointerOverCommentCard = false },
                    onEdit = {
                        hoveredHighlight = null
                        pointerOverHighlight = false
                        pointerOverCommentCard = false
                        editingCommentHighlight = activeHover.first
                    },
                )
            }

            // Editorial modal dialogue for adding or editing a highlight comment
            editingCommentHighlight?.let { hl ->
                DesktopHighlightCommentEditorDialog(
                    highlight = hl,
                    onSave = { comment ->
                        updateHighlightComment(hl, comment)
                        editingCommentHighlight = null
                        focusRequester.requestFocus()
                    },
                    onRemoveComment = {
                        updateHighlightComment(hl, "")
                        editingCommentHighlight = null
                        focusRequester.requestFocus()
                    },
                    onDismiss = {
                        editingCommentHighlight = null
                        focusRequester.requestFocus()
                    },
                )
            }

            // Sleek, fixed-width customizable reading progress bar (no next/prev arrows; title never resizes track)
            val barTitle = if (isPaperMode && pageCount > 0) {
                val base = activeTocTitle ?: book.title
                val partTag = t("p. ${currentPage + 1} · Part ${paperPart + 1}/4", "pág. ${currentPage + 1} · Parte ${paperPart + 1}/4")
                if (base.isNotBlank()) "$partTag  ·  $base" else partTag
            } else {
                activeTocTitle ?: book.title
            }
            DesktopReaderProgressBar(
                position = progressBarPosition,
                currentPage = if (isPaperMode) currentPaperSlot else currentPage,
                pageCount = if (isPaperMode) totalPaperSlots else pageCount,
                title = barTitle,
                rtl = isRtlMode,
                onScrubToPage = { target ->
                    if (isPaperMode) {
                        jumpToPage(PaperReadingLayout.pdfPageForSlot(target), PaperReadingLayout.partForSlot(target))
                    } else {
                        jumpToPage(target)
                    }
                },
                onPageCounterClick = { showJumpDialog = true },
            )

            // Optional Always-On Mini-HUD (top-left of canvas)
            if (miniHud && pageCount > 0) {
                val timeStr = remember(currentPage, paperPart) { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
                val battery = remember { WindowsPlatform.getBatteryPercent() }
                val label = buildString {
                    if (isPaperMode) {
                        append("${currentPaperSlot + 1}/$totalPaperSlots")
                    } else {
                        append("${currentPage + 1}/$pageCount")
                    }
                    append("  ·  ")
                    append(timeStr)
                    if (battery != null) append("  ·  $battery%")
                }
                DesktopReaderMiniHud(
                    label = label,
                    lightBackground = backdrop.luminance() > 0.5f,
                )
            }

            if (toastMessage != null) {
                DesktopReaderToast(toastMessage!!)
            }
        }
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

    translateText?.let { initialQuery ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.36f))
                .clickable { translateText = null; focusRequester.requestFocus() },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Ink.Surface,
                border = BorderStroke(0.75.dp, Ink.Line),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .widthIn(min = 500.dp, max = 660.dp)
                    .fillMaxWidth(0.72f)
                    .clickable(enabled = false) {},
            ) {
                TranslationPanel(
                    initialText = initialQuery,
                    sourceLang = translateSourceLang,
                    targetLang = translateTargetLang,
                    onSourceLangChange = { code ->
                        translateSourceLang = code
                        onUpdatePreferences { it.copy(translateSourceLang = code) }
                    },
                    onTargetLangChange = { code ->
                        translateTargetLang = code
                        onUpdatePreferences { it.copy(translateTargetLang = code) }
                    },
                    onClose = { translateText = null; focusRequester.requestFocus() },
                    minBoxHeight = 200.dp,
                    maxBoxHeight = 340.dp,
                    initialTranslatedOverride = initialTranslateResultOverride,
                    initialDetectedLangOverride = initialTranslateDetectedLangOverride,
                    onCopied = { toastMessage = tr("Translation copied", "Traducción copiada") },
                    modifier = Modifier.padding(18.dp),
                )
            }
        }
    }

    if (showExportDialog) {
        val summary = remember(highlights, drawings) {
            BookAnnotationSummary(
                highlightCount = highlights.size,
                commentCount = highlights.count { it.comment.isNotBlank() },
                drawingCount = drawings.size,
            )
        }
        fun exportPdfChoice(includeAnnotations: Boolean) {
            showExportDialog = false
            scope.launch(Dispatchers.IO) {
                val defaultName = sanitizePdfFileName(book.title)
                val dest = WindowsPlatform.pickExportBookFile(
                    defaultName = defaultName,
                    format = BookFormat.PDF,
                    initialDir = pdfFile.parentFile ?: File(System.getProperty("user.home", ".")),
                ) ?: return@launch
                runCatching {
                    DesktopPdfAnnotationExporter.exportBook(
                        bookId = book.id,
                        sourceFile = pdfFile,
                        destinationFile = dest,
                        includeAnnotations = includeAnnotations,
                        db = db,
                    )
                }.onSuccess {
                    toastMessage = tr("Exported ${dest.name}", "Exportado ${dest.name}")
                }.onFailure { err ->
                    toastMessage = err.message ?: tr("Could not export PDF.", "No se pudo exportar el PDF.")
                }
            }
        }
        ExportAnnotationsChoiceDialog(
            isShare = false,
            format = BookFormat.PDF,
            bookTitle = book.title,
            summary = summary,
            onChooseWithAnnotations = { exportPdfChoice(true) },
            onChooseRawFile = { exportPdfChoice(false) },
            onDismiss = { showExportDialog = false; focusRequester.requestFocus() },
        )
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PdfPageSurface(
    engine: DesktopPdfEngine,
    pageIndex: Int,
    paperPart: Int = -1,
    pageTheme: PageTheme,
    cropMargins: Boolean,
    maxWidthDp: androidx.compose.ui.unit.Dp,
    onWidthMeasured: ((Int) -> Unit)? = null,
    onEdgeClick: ((Boolean) -> Unit)? = null,
    hasSelection: Boolean = false,
    onClearSelection: () -> Unit = {},
    highlights: List<PdfHighlightEntity> = emptyList(),
    drawings: List<PdfDrawingEntity> = emptyList(),
    highlighterToolActive: Boolean = false,
    activeHighlightColorArgb: Int = PdfHighlightColors.DEFAULT_COLOR,
    drawingToolActive: Boolean = false,
    drawingEraserActive: Boolean = false,
    drawingColorArgb: Int = DrawingColors.DEFAULT_COLOR,
    drawingStrokeWidth: Float = DrawingColors.DEFAULT_STROKE_WIDTH,
    onDrawingStrokeFinished: (List<DrawingPoint>) -> Unit = {},
    onEraseDrawingStroke: (String) -> Unit = {},
    onHighlightDragFinished: (String, List<NormalizedRect>) -> Unit = { _, _ -> },
    onHighlightClicked: (PdfHighlightEntity) -> Unit = {},
    canvasCoords: LayoutCoordinates? = null,
    initialHoveredHighlightId: String? = null,
    onHighlightHovered: ((PdfHighlightEntity, Rect) -> Unit)? = null,
    onHighlightHoverExited: ((String) -> Unit)? = null,
    searchMatches: List<PdfSearchMatch>,
    activeMatch: PdfSearchMatch?,
    selectedRects: List<NormalizedRect>,
    onTextSelected: (String, List<NormalizedRect>) -> Unit,
    onLinkClicked: (PdfLink) -> Unit,
) {
    // Consecutive pages can reuse a layout node without another size change.
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val targetWidthPx = boxSize.width
    val pageSize = engine.effectivePageSize(pageIndex, cropMargins, paperPart)
    val aspect = pageSize.width / pageSize.height.coerceAtLeast(1f)
    val crop = engine.effectiveCrop(pageIndex, cropMargins, paperPart)
    val edgeClick by rememberUpdatedState(onEdgeClick)
    val latestHasSelection by rememberUpdatedState(hasSelection)
    val latestClearSelection by rememberUpdatedState(onClearSelection)
    val latestHighlighterTool by rememberUpdatedState(highlighterToolActive)
    val latestDrawingTool by rememberUpdatedState(drawingToolActive)
    val latestDrawingEraser by rememberUpdatedState(drawingEraserActive)
    val latestOnDrawingFinished by rememberUpdatedState(onDrawingStrokeFinished)
    val latestOnEraseDrawing by rememberUpdatedState(onEraseDrawingStroke)
    val latestOnHighlightDragFinished by rememberUpdatedState(onHighlightDragFinished)
    val latestOnHighlightClicked by rememberUpdatedState(onHighlightClicked)
    val latestCanvasCoords by rememberUpdatedState(canvasCoords)
    val latestOnHighlightHovered by rememberUpdatedState(onHighlightHovered)
    val latestOnHighlightHoverExited by rememberUpdatedState(onHighlightHoverExited)
    var pageCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var hoveredCommentHighlightId by remember(pageIndex, paperPart) { mutableStateOf<String?>(null) }
    val parsedHighlights = remember(highlights) {
        highlights.mapNotNull { hl ->
            val rects = PdfHighlightCodec.decodeRects(hl.rectsJson)
            if (rects.isEmpty()) null else hl to rects
        }
    }
    val parsedDrawings = remember(drawings) {
        drawings.mapNotNull { dr ->
            val pts = DrawingCodec.decodePoints(dr.pointsJson)
            if (pts.isEmpty()) null else dr to pts
        }
    }
    val latestParsedDrawings by rememberUpdatedState(parsedDrawings)
    var activeDrawingPoints by remember(pageIndex, paperPart) { mutableStateOf<List<DrawingPoint>>(emptyList()) }
    val erasedIdsThisDrag = remember(pageIndex, paperPart) { HashSet<String>() }
    fun highlightCanvasRect(rects: List<HighlightRect>): Rect? {
        val pCoords = pageCoords?.takeIf { it.isAttached } ?: return null
        val cCoords = latestCanvasCoords?.takeIf { it.isAttached } ?: return null
        if (boxSize.width <= 0 || boxSize.height <= 0) return null
        var minL = Float.POSITIVE_INFINITY
        var minT = Float.POSITIVE_INFINITY
        var maxR = Float.NEGATIVE_INFINITY
        var maxB = Float.NEGATIVE_INFINITY
        for (hr in rects) {
            val r = crop.project(NormalizedRect(hr.left, hr.top, hr.right, hr.bottom))
            if (r.right <= 0f || r.left >= 1f || r.bottom <= 0f || r.top >= 1f) continue
            minL = min(minL, r.left * boxSize.width)
            minT = min(minT, r.top * boxSize.height)
            maxR = max(maxR, r.right * boxSize.width)
            maxB = max(maxB, r.bottom * boxSize.height)
        }
        if (!minL.isFinite() || !maxR.isFinite()) return null
        val topLeft = cCoords.localPositionOf(pCoords, Offset(minL, minT))
        val bottomRight = cCoords.localPositionOf(pCoords, Offset(maxR, maxB))
        return Rect(topLeft, bottomRight)
    }
    LaunchedEffect(initialHoveredHighlightId, parsedHighlights, pageCoords, canvasCoords, boxSize, crop) {
        val targetId = initialHoveredHighlightId ?: return@LaunchedEffect
        val match = parsedHighlights.firstOrNull { (hl, _) -> hl.id == targetId && hl.comment.isNotBlank() } ?: return@LaunchedEffect
        val anchor = highlightCanvasRect(match.second) ?: return@LaunchedEffect
        latestOnHighlightHovered?.invoke(match.first, anchor)
    }
    val useLcdText = pageTheme == PageTheme.ORIGINAL || pageTheme == PageTheme.SEPIA
    var bitmap by remember(engine, pageIndex, paperPart, cropMargins) {
        mutableStateOf(
            if (targetWidthPx > 0) engine.getCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText, part = paperPart) else null,
        )
    }
    var isPreviewBitmap by remember(engine, pageIndex, paperPart, cropMargins) { mutableStateOf(false) }
    var renderError by remember(engine, pageIndex, paperPart, targetWidthPx, cropMargins) { mutableStateOf<String?>(null) }
    var retryTick by remember(engine, pageIndex, paperPart) { mutableStateOf(0) }
    var links by remember(engine, pageIndex) { mutableStateOf<List<PdfLink>>(emptyList()) }
    var words by remember(engine, pageIndex) { mutableStateOf<List<PdfWord>>(emptyList()) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var lastDragPicked by remember(pageIndex, paperPart) { mutableStateOf<Pair<String, List<NormalizedRect>>?>(null) }

    LaunchedEffect(engine, pageIndex, paperPart, targetWidthPx, cropMargins, useLcdText, retryTick) {
        if (targetWidthPx <= 0) return@LaunchedEffect
        renderError = null
        val exactCached = engine.hasExactCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText, part = paperPart)
        if (exactCached) {
            bitmap = engine.getCachedBitmapForWidth(pageIndex, targetWidthPx, cropMargins, lcdText = useLcdText, part = paperPart)
            isPreviewBitmap = false
        } else {
            // Only debounce when scaling an already-sharp bitmap (e.g. live Ctrl+Scroll zooming).
            // With native PDFium (~10 ms/page), skip low-res preview flash when PDFium is active.
            if (bitmap != null && !isPreviewBitmap) {
                delay(if (engine.usingNativePdfium) 45L else 90L)
            } else if (bitmap == null && !engine.usingNativePdfium) {
                val previewDpi = engine.previewDpi(pageIndex, cropMargins)
                runCatching {
                    engine.renderPage(pageIndex, targetDpi = previewDpi, cropEnabled = cropMargins, part = paperPart)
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
                    part = paperPart,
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
            .onGloballyPositioned { pageCoords = it }
            .onSizeChanged {
                boxSize = it
                if (it.width > 0) onWidthMeasured?.invoke(it.width)
            }
            .onPointerEvent(PointerEventType.Move) { ev ->
                if (dragStart != null || boxSize.width <= 0 || boxSize.height <= 0) return@onPointerEvent
                val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                val nx = crop.left + (pos.x / boxSize.width) * crop.widthFraction
                val ny = crop.top + (pos.y / boxSize.height) * crop.heightFraction
                val hit = parsedHighlights.lastOrNull { (hl, rects) ->
                    hl.comment.isNotBlank() && rects.any { r ->
                        nx in (r.left - 0.004f)..(r.right + 0.004f) && ny in (r.top - 0.004f)..(r.bottom + 0.004f)
                    }
                }
                if (hit != null) {
                    val anchor = highlightCanvasRect(hit.second)
                    if (anchor != null) {
                        hoveredCommentHighlightId = hit.first.id
                        latestOnHighlightHovered?.invoke(hit.first, anchor)
                    }
                } else if (hoveredCommentHighlightId != null) {
                    val exitedId = hoveredCommentHighlightId!!
                    hoveredCommentHighlightId = null
                    latestOnHighlightHoverExited?.invoke(exitedId)
                }
            }
            .onPointerEvent(PointerEventType.Exit) {
                hoveredCommentHighlightId?.let { exitedId ->
                    hoveredCommentHighlightId = null
                    latestOnHighlightHoverExited?.invoke(exitedId)
                }
            }
            .pointerInput(links, parsedHighlights, boxSize, crop) {
                detectTapGestures { offset ->
                    if (boxSize.width <= 0 || boxSize.height <= 0) return@detectTapGestures
                    val x = offset.x / boxSize.width
                    val nx = (crop.left + x * crop.widthFraction).coerceIn(0f, 1f)
                    val ny = (crop.top + offset.y / boxSize.height * crop.heightFraction).coerceIn(0f, 1f)
                    if (latestDrawingTool) {
                        if (latestDrawingEraser) {
                            val radiusNorm = ((18f / boxSize.width.toFloat()) * crop.widthFraction).coerceAtLeast(0.012f)
                            val hitDr = latestParsedDrawings.lastOrNull { (dr, pts) ->
                                DrawingCodec.hitsStroke(pts, nx, ny, max(radiusNorm, DrawingColors.sanitizeStrokeWidth(dr.strokeWidth) * 1.6f))
                            }
                            if (hitDr != null) latestOnEraseDrawing(hitDr.first.id)
                        } else {
                            latestOnDrawingFinished(listOf(DrawingPoint(nx, ny)))
                        }
                        return@detectTapGestures
                    }
                    val hit = links.firstOrNull {
                        nx in it.bounds.left..it.bounds.right && ny in it.bounds.top..it.bounds.bottom
                    }
                    if (hit != null) {
                        latestClearSelection()
                        onLinkClicked(hit)
                        return@detectTapGestures
                    }
                    val hitHl = parsedHighlights.lastOrNull { (_, rects) ->
                        rects.any { r -> nx in (r.left - 0.004f)..(r.right + 0.004f) && ny in (r.top - 0.004f)..(r.bottom + 0.004f) }
                    }?.first
                    when {
                        hitHl != null -> latestOnHighlightClicked(hitHl)
                        latestHasSelection -> latestClearSelection()
                        x < 0.2f || x > 0.8f -> edgeClick?.invoke(x > 0.8f)
                    }
                }
            }
            .pointerInput(engine, pageIndex, paperPart, boxSize, crop) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (latestDrawingTool) {
                            erasedIdsThisDrag.clear()
                            if (boxSize.width > 0 && boxSize.height > 0) {
                                val nx = (crop.left + (start.x / boxSize.width) * crop.widthFraction).coerceIn(0f, 1f)
                                val ny = (crop.top + (start.y / boxSize.height) * crop.heightFraction).coerceIn(0f, 1f)
                                if (latestDrawingEraser) {
                                    val radiusNorm = ((18f / boxSize.width.toFloat()) * crop.widthFraction).coerceAtLeast(0.012f)
                                    for (i in latestParsedDrawings.lastIndex downTo 0) {
                                        val (dr, pts) = latestParsedDrawings[i]
                                        if (dr.id in erasedIdsThisDrag) continue
                                        if (DrawingCodec.hitsStroke(pts, nx, ny, max(radiusNorm, DrawingColors.sanitizeStrokeWidth(dr.strokeWidth) * 1.6f))) {
                                            erasedIdsThisDrag += dr.id
                                            latestOnEraseDrawing(dr.id)
                                        }
                                    }
                                } else {
                                    activeDrawingPoints = listOf(DrawingPoint(nx, ny))
                                }
                            }
                            return@detectDragGestures
                        }
                        if (latestHasSelection) latestClearSelection()
                        dragStart = start
                        lastDragPicked = null
                        if (words.isEmpty()) {
                            scope.launch { words = engine.extractPageWords(pageIndex) }
                        }
                    },
                    onDrag = { change, _ ->
                        if (latestDrawingTool) {
                            change.consume()
                            if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                            val nx = (crop.left + (change.position.x / boxSize.width) * crop.widthFraction).coerceIn(0f, 1f)
                            val ny = (crop.top + (change.position.y / boxSize.height) * crop.heightFraction).coerceIn(0f, 1f)
                            if (latestDrawingEraser) {
                                val radiusNorm = ((18f / boxSize.width.toFloat()) * crop.widthFraction).coerceAtLeast(0.012f)
                                for (i in latestParsedDrawings.lastIndex downTo 0) {
                                    val (dr, pts) = latestParsedDrawings[i]
                                    if (dr.id in erasedIdsThisDrag) continue
                                    if (DrawingCodec.hitsStroke(pts, nx, ny, max(radiusNorm, DrawingColors.sanitizeStrokeWidth(dr.strokeWidth) * 1.6f))) {
                                        erasedIdsThisDrag += dr.id
                                        latestOnEraseDrawing(dr.id)
                                    }
                                }
                            } else {
                                val last = activeDrawingPoints.lastOrNull()
                                if (last == null || hypot(nx - last.x, ny - last.y) >= 0.001f) {
                                    activeDrawingPoints = activeDrawingPoints + DrawingPoint(nx, ny)
                                }
                            }
                            return@detectDragGestures
                        }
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
                            val text = picked.joinToString(" ") { it.text }
                            val rects = picked.map { it.bounds }
                            lastDragPicked = text to rects
                            onTextSelected(text, rects)
                        }
                    },
                    onDragEnd = {
                        if (latestDrawingTool) {
                            if (!latestDrawingEraser && activeDrawingPoints.isNotEmpty()) {
                                val committed = activeDrawingPoints
                                activeDrawingPoints = emptyList()
                                latestOnDrawingFinished(committed)
                            } else {
                                activeDrawingPoints = emptyList()
                            }
                            erasedIdsThisDrag.clear()
                            return@detectDragGestures
                        }
                        dragStart = null
                        val picked = lastDragPicked
                        lastDragPicked = null
                        if (latestHighlighterTool && picked != null && picked.second.isNotEmpty()) {
                            latestOnHighlightDragFinished(picked.first, picked.second)
                        }
                    },
                    onDragCancel = {
                        activeDrawingPoints = emptyList()
                        erasedIdsThisDrag.clear()
                        dragStart = null
                        lastDragPicked = null
                    },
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

        // Highlights & freehand drawings overlay (saved highlights, saved drawings, live stroke, search & selection)
        val useMultiplyHighlights = pageTheme == PageTheme.ORIGINAL || pageTheme == PageTheme.SEPIA
        val darkPage = !useMultiplyHighlights
        if (parsedHighlights.isNotEmpty() || parsedDrawings.isNotEmpty() || activeDrawingPoints.isNotEmpty() || searchMatches.isNotEmpty() || selectedRects.isNotEmpty()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                clipRect {
                    val corner = CornerRadius(2.5f, 2.5f)
                    for ((hl, rects) in parsedHighlights) {
                        val fillColor = if (useMultiplyHighlights) {
                            Color(PdfHighlightColors.multiplyTintArgb(hl.colorArgb, 0.44f))
                        } else {
                            Color(PdfHighlightColors.translucentArgb(hl.colorArgb, 0.36f))
                        }
                        val blend = if (useMultiplyHighlights) BlendMode.Multiply else BlendMode.SrcOver
                        val hasComment = hl.comment.isNotBlank()
                        val underlineColor = if (hasComment) {
                            val cleanBase = PdfHighlightColors.sanitizeColor(hl.colorArgb)
                            if (useMultiplyHighlights) {
                                Color(PdfHighlightColors.multiplyTintArgb(cleanBase, 0.88f))
                            } else {
                                Color(PdfHighlightColors.translucentArgb(cleanBase, 0.85f))
                            }
                        } else Color.Transparent
                        for (hr in rects) {
                            val r = crop.project(NormalizedRect(hr.left, hr.top, hr.right, hr.bottom))
                            if (r.right <= 0f || r.left >= 1f || r.bottom <= 0f || r.top >= 1f) continue
                            val leftPx = r.left * size.width
                            val topPx = r.top * size.height
                            val widthPx = r.width * size.width
                            val heightPx = r.height * size.height
                            drawRoundRect(
                                color = fillColor,
                                topLeft = Offset(leftPx, topPx),
                                size = Size(widthPx, heightPx),
                                cornerRadius = corner,
                                blendMode = blend,
                            )
                            if (hasComment && widthPx > 4f) {
                                val lineY = topPx + heightPx
                                drawLine(
                                    color = underlineColor,
                                    start = Offset(leftPx + 1.5f, lineY),
                                    end = Offset(leftPx + widthPx - 1.5f, lineY),
                                    strokeWidth = 1.6f,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                    }

                    // Draw saved freehand ink strokes + live active stroke
                    val fullUncroppedW = (size.width / crop.widthFraction.coerceAtLeast(0.05f)).coerceAtLeast(1f)
                    fun drawPdfStroke(points: List<DrawingPoint>, argb: Int, widthNorm: Float) {
                        if (points.isEmpty()) return
                        val cw = crop.widthFraction.coerceAtLeast(0.05f)
                        val ch = crop.heightFraction.coerceAtLeast(0.05f)
                        val strokePx = (DrawingColors.sanitizeStrokeWidth(widthNorm) * fullUncroppedW).coerceAtLeast(1.5f)
                        val color = Color(DrawingColors.displayColorForTheme(argb, darkPage))
                        if (points.size == 1) {
                            val sx = ((points[0].x - crop.left) / cw) * size.width
                            val sy = ((points[0].y - crop.top) / ch) * size.height
                            drawCircle(color = color, radius = strokePx * 0.55f, center = Offset(sx, sy))
                            return
                        }
                        val path = Path()
                        var px = ((points[0].x - crop.left) / cw) * size.width
                        var py = ((points[0].y - crop.top) / ch) * size.height
                        path.moveTo(px, py)
                        for (i in 1 until points.size) {
                            val cx = ((points[i].x - crop.left) / cw) * size.width
                            val cy = ((points[i].y - crop.top) / ch) * size.height
                            path.quadraticTo(px, py, (px + cx) * 0.5f, (py + cy) * 0.5f)
                            px = cx
                            py = cy
                        }
                        path.lineTo(px, py)
                        drawPath(
                            path = path,
                            color = color,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                    for ((dr, pts) in parsedDrawings) {
                        drawPdfStroke(pts, dr.colorArgb, dr.strokeWidth)
                    }
                    if (activeDrawingPoints.isNotEmpty()) {
                        drawPdfStroke(activeDrawingPoints, drawingColorArgb, drawingStrokeWidth)
                    }
                    for (m in searchMatches) {
                        val isActive = m == activeMatch
                        val fill = if (isActive) warm.copy(alpha = 0.42f) else accent.copy(alpha = 0.28f)
                        for (bounds in m.bounds) {
                            val r = crop.project(bounds)
                            if (r.right <= 0f || r.left >= 1f || r.bottom <= 0f || r.top >= 1f) continue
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
                    val selColor = if (highlighterToolActive) {
                        Color(PdfHighlightColors.translucentArgb(activeHighlightColorArgb, 0.40f))
                    } else {
                        accent.copy(alpha = 0.35f)
                    }
                    for (bounds in selectedRects) {
                        val r = crop.project(bounds)
                        if (r.right <= 0f || r.left >= 1f || r.bottom <= 0f || r.top >= 1f) continue
                        drawRect(
                            color = selColor,
                            topLeft = Offset(r.left * size.width, r.top * size.height),
                            size = Size(r.width * size.width, r.height * size.height),
                        )
                    }
                }
            }
        }
    }
}

internal fun mergeHighlightLineRects(rects: List<NormalizedRect>): List<HighlightRect> {
    if (rects.isEmpty()) return emptyList()
    val valid = rects
        .filter { it.width > 0.0001f && it.height > 0.0001f }
        .sortedWith(compareBy<NormalizedRect> { it.top }.thenBy { it.left })
    if (valid.isEmpty()) return emptyList()
    val merged = ArrayList<HighlightRect>()
    var curL = valid[0].left
    var curT = valid[0].top
    var curR = valid[0].right
    var curB = valid[0].bottom
    for (i in 1 until valid.size) {
        val r = valid[i]
        val curH = (curB - curT).coerceAtLeast(0.002f)
        val rH = (r.bottom - r.top).coerceAtLeast(0.002f)
        val curCenterY = (curT + curB) * 0.5f
        val rCenterY = (r.top + r.bottom) * 0.5f
        val sameLine = abs(curCenterY - rCenterY) <= max(curH, rH) * 0.65f &&
            r.left <= curR + max(curH, rH) * 2.5f &&
            r.left >= curL - max(curH, rH) * 1.5f
        if (sameLine) {
            curL = min(curL, r.left)
            curT = min(curT, r.top)
            curR = max(curR, r.right)
            curB = max(curB, r.bottom)
        } else {
            merged += HighlightRect(curL.coerceIn(0f, 1f), curT.coerceIn(0f, 1f), curR.coerceIn(0f, 1f), curB.coerceIn(0f, 1f))
            curL = r.left
            curT = r.top
            curR = r.right
            curB = r.bottom
        }
    }
    merged += HighlightRect(curL.coerceIn(0f, 1f), curT.coerceIn(0f, 1f), curR.coerceIn(0f, 1f), curB.coerceIn(0f, 1f))
    return merged
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopHighlightCommentDialogCard(
    highlight: PdfHighlightEntity,
    anchorRect: Rect,
    canvasSize: IntSize,
    topClearancePx: Int,
    bottomClearancePx: Int,
    onPointerEnter: () -> Unit,
    onPointerExit: () -> Unit,
    onEdit: () -> Unit,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 16.dp.roundToPx() }
    val gapPx = with(density) { 10.dp.roundToPx() }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val accentColor = Color(PdfHighlightColors.sanitizeColor(highlight.colorArgb))

    val offset = remember(anchorRect, canvasSize, cardSize, topClearancePx, bottomClearancePx) {
        val w = canvasSize.width.coerceAtLeast(1)
        val h = canvasSize.height.coerceAtLeast(1)
        val cw = cardSize.width.coerceAtLeast(with(density) { 280.dp.roundToPx() })
        val ch = cardSize.height.coerceAtLeast(with(density) { 112.dp.roundToPx() })
        val maxX = (w - cw - marginPx).coerceAtLeast(marginPx)
        val maxY = (h - ch - bottomClearancePx).coerceAtLeast(topClearancePx)
        val preferredX = (anchorRect.center.x - cw / 2f).roundToInt().coerceIn(marginPx, maxX)
        val aboveY = (anchorRect.top - ch - gapPx).roundToInt()
        val belowY = (anchorRect.bottom + gapPx).roundToInt()
        val preferredY = when {
            aboveY >= topClearancePx -> aboveY
            belowY <= maxY -> belowY
            else -> aboveY.coerceIn(topClearancePx, maxY)
        }
        IntOffset(preferredX, preferredY)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Ink.Surface,
        border = BorderStroke(0.75.dp, Ink.Line),
        shadowElevation = 10.dp,
        modifier = Modifier
            .offset { offset }
            .widthIn(min = 248.dp, max = 350.dp)
            .onSizeChanged { cardSize = it }
            .onPointerEvent(PointerEventType.Enter) { onPointerEnter() }
            .onPointerEvent(PointerEventType.Exit) { onPointerExit() },
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
                Text(
                    text = t("Note · Page ${highlight.page + 1}", "Nota · Página ${highlight.page + 1}"),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(24.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(
                        Symbols.Edit,
                        t("Edit comment", "Editar comentario"),
                        tint = Ink.Accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Ink.Line.copy(alpha = 0.55f),
                thickness = 0.5.dp,
            )
            if (highlight.text.isNotBlank()) {
                Text(
                    text = "“${highlight.text}”",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .fillMaxHeight()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(accentColor),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = highlight.comment,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 19.sp,
                        color = Ink.Text,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopHighlightCommentEditorDialog(
    highlight: PdfHighlightEntity,
    onSave: (String) -> Unit,
    onRemoveComment: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(highlight.id) { mutableStateOf(highlight.comment) }
    val fieldFocus = remember { FocusRequester() }
    val accentColor = Color(PdfHighlightColors.sanitizeColor(highlight.colorArgb))
    val hasExisting = highlight.comment.isNotBlank()

    LaunchedEffect(highlight.id) {
        runCatching { fieldFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                detectTapGestures { onDismiss() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Ink.Surface,
            border = BorderStroke(0.75.dp, Ink.Line),
            shadowElevation = 14.dp,
            modifier = Modifier
                .widthIn(min = 380.dp, max = 460.dp)
                .padding(24.dp)
                .pointerInput(Unit) { detectTapGestures { /* consume clicks inside dialog */ } },
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (hasExisting) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.Text,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
                if (highlight.text.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(accentColor),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = highlight.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 2000) draft = it },
                    placeholder = { Text(t("Write a comment or note…", "Escribe un comentario o nota…"), color = Ink.Muted) },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocus)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when {
                                ev.key == Key.Escape -> { onDismiss(); true }
                                ev.isCtrlPressed && ev.key == Key.Enter -> { onSave(draft); true }
                                else -> false
                            }
                        },
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasExisting) {
                        TextButton(onClick = onRemoveComment) {
                            Text(t("Remove comment", "Eliminar comentario"), color = Ink.Error)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text(t("Cancel", "Cancelar"), color = Ink.Muted)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(draft) },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    ) {
                        Text(t("Save", "Guardar"))
                    }
                }
            }
        }
    }
}
