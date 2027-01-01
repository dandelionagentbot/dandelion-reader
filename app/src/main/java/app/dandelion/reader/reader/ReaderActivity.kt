package app.dandelion.reader.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dandelion.reader.ai.ReaderAiConversationPanel
import app.dandelion.reader.data.AppPreferences
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.PaperReadingLayout
import app.dandelion.reader.data.PdfBookmarkEntity
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.localizedLabel
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clip
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.PdfDrawingEntity
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.translate.TranslationPanel
import app.dandelion.reader.tts.ReadAloudPanel
import app.dandelion.reader.ui.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class ReaderActivity : ComponentActivity() {
    internal val volumeKeyEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    internal val navKeyEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    @Volatile internal var volumeKeyNavEnabled: Boolean = true
    @Volatile internal var keyboardNavEnabled: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { DandelionTheme(darkSystemBars = true) { ReaderScreen(this) } }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumeKeyNavEnabled && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            volumeKeyEvents.tryEmit(keyCode)
            return true
        }
        if (keyboardNavEnabled && keyCode in setOf(
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_SPACE,
            )
        ) {
            navKeyEvents.tryEmit(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumeKeyNavEnabled && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

private class ViewReference { var view: PdfReaderView? = null; var barsVisible: Boolean? = null }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ReaderScreen(activity: ReaderActivity, vm: ReaderViewModel = viewModel()) {
    val epubDoc by vm.epubDocument.collectAsStateWithLifecycle()
    if (epubDoc != null) {
        AndroidEpubReaderScreen(activity = activity, vm = vm, doc = epubDoc!!)
        return
    }
    val document by vm.document.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val passwordRequired by vm.passwordRequired.collectAsStateWithLifecycle()
    val passwordError by vm.passwordError.collectAsStateWithLifecycle()
    val unlocking by vm.unlocking.collectAsStateWithLifecycle()
    val bookTitle by vm.bookTitle.collectAsStateWithLifecycle()
    val pageError by vm.pageError.collectAsStateWithLifecycle()
    val toc by vm.toc.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val highlights by vm.highlights.collectAsStateWithLifecycle()
    val drawings by vm.drawings.collectAsStateWithLifecycle()
    val openRouterConfig by vm.openRouterConfig.collectAsStateWithLifecycle()
    val aiState by vm.aiState.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val searchMatches by vm.searchMatches.collectAsStateWithLifecycle()
    val activeMatchIndex by vm.activeMatchIndex.collectAsStateWithLifecycle()
    val jumpMatch by vm.jumpMatch.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val returnAnchor by vm.returnAnchor.collectAsStateWithLifecycle()
    val readAloudState by vm.readAloudState.collectAsStateWithLifecycle()
    val readAloudPageReq by vm.readAloudPageRequest.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val snackbar = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var controls by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showReadAloud by rememberSaveable { mutableStateOf(false) }
    var showAiChat by rememberSaveable { mutableStateOf(false) }
    var showOpenRouterSettings by rememberSaveable { mutableStateOf(false) }
    var showModeMenu by remember { mutableStateOf(false) }
    var showJump by rememberSaveable { mutableStateOf(false) }
    var drawingMode by rememberSaveable { mutableStateOf(false) }
    var drawingEraser by rememberSaveable { mutableStateOf(false) }
    var translateText by rememberSaveable { mutableStateOf<String?>(null) }
    val palette = LocalAppPalette.current
    var pendingExternalUri by rememberSaveable { mutableStateOf<String?>(null) }
    var slider by remember { mutableStateOf<Float?>(null) }
    var lastScrubbedPage by remember { mutableStateOf<Int?>(null) }
    var visiblePages by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selectionBounds by remember { mutableStateOf<RectF?>(null) }
    var activeHighlight by remember { mutableStateOf<Pair<PdfHighlightEntity, RectF>?>(null) }
    var revealedCommentHighlight by remember { mutableStateOf<Pair<PdfHighlightEntity, RectF>?>(null) }
    var editingCommentHighlight by remember { mutableStateOf<PdfHighlightEntity?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var dimmingPreview by remember { mutableStateOf<Float?>(null) }
    var highlightColorPreview by remember { mutableStateOf<Int?>(null) }
    var drawingColorPreview by remember { mutableStateOf<Int?>(null) }
    val reference = remember { ViewReference() }
    val modeOpacity = remember { Animatable(1f) }
    var hasInitializedMode by remember { mutableStateOf(false) }

    val autoDoublePageActive = isLandscape && preferences.pdfDoublePageLandscape && mode == ReadingMode.BOOK
    val effectiveMode = if (autoDoublePageActive) ReadingMode.DOUBLE_PAGE else mode
    val effectiveRtl = effectiveMode == ReadingMode.DOUBLE_PAGE && preferences.pdfDoublePageRtl
    val isPaperMode = effectiveMode == ReadingMode.PAPER
    val totalScrubSteps = if (isPaperMode) PaperReadingLayout.virtualPageCount(progress.pageCount) else progress.pageCount
    val currentScrubStep = if (isPaperMode) {
        PaperReadingLayout.virtualSlot(progress.page, PaperReadingLayout.partFromFraction(progress.offset))
            .coerceIn(0, (totalScrubSteps - 1).coerceAtLeast(0))
    } else {
        progress.page.coerceIn(0, (progress.pageCount - 1).coerceAtLeast(0))
    }

    val bookmarkedPages = remember(bookmarks) { bookmarks.mapTo(HashSet()) { it.page } }
    val activePages = visiblePages.ifEmpty { listOf(progress.page) }
    val isCurrentBookmarked = activePages.any { it in bookmarkedPages }

    BackHandler(enabled = drawingMode || translateText != null || selection != null || activeHighlight != null || revealedCommentHighlight != null || searchOpen) {
        if (translateText != null) translateText = null
        else if (drawingMode) { drawingMode = false; drawingEraser = false }
        else if (selection != null) vm.clearSelection()
        else if (revealedCommentHighlight != null) revealedCommentHighlight = null
        else if (activeHighlight != null) activeHighlight = null
        else if (searchOpen) { searchOpen = false; vm.clearSearch() }
    }

    LaunchedEffect(controls) {
        if (!controls) {
            val maxStep = (totalScrubSteps - 1).coerceAtLeast(0)
            val pending = (slider?.roundToInt() ?: lastScrubbedPage)?.coerceIn(0, maxStep)
            slider = null
            lastScrubbedPage = null
            if (pending != null) {
                if (isPaperMode) {
                    reference.view?.finishScrub(PaperReadingLayout.pdfPageForSlot(pending), PaperReadingLayout.partForSlot(pending))
                } else {
                    reference.view?.finishScrub(pending)
                }
            }
        }
    }
    LaunchedEffect(highlights) {
        activeHighlight?.let { current ->
            val updated = highlights.firstOrNull { it.id == current.first.id }
            activeHighlight = if (updated != null) updated to current.second else null
        }
        revealedCommentHighlight?.let { current ->
            val updated = highlights.firstOrNull { it.id == current.first.id }
            revealedCommentHighlight = if (updated != null) updated to current.second else null
        }
        editingCommentHighlight?.let { current ->
            editingCommentHighlight = highlights.firstOrNull { it.id == current.id } ?: current
        }
    }
    LaunchedEffect(jumpMatch) {
        jumpMatch?.let { match ->
            reference.view?.position()?.let { cur ->
                if (cur.page != match.page && vm.returnAnchor.value == null) {
                    vm.recordReturnPoint(cur, destinationPage = match.page)
                }
            }
            reference.view?.jumpToMatch(match)
            vm.jumpMatch.value = null
        }
    }
    LaunchedEffect(readAloudPageReq) {
        val target = readAloudPageReq ?: return@LaunchedEffect
        vm.consumeReadAloudPageRequest()
        val cur = reference.view?.position()?.page
        if (cur != target && target in 0 until progress.pageCount) {
            reference.view?.jumpTo(target)
        }
    }
    LaunchedEffect(effectiveMode, effectiveRtl) {
        if (!hasInitializedMode) {
            hasInitializedMode = true
        } else if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            modeOpacity.snapTo(.5f)
            modeOpacity.animateTo(1f, tween(140))
        } else {
            modeOpacity.snapTo(1f)
        }
    }
    LaunchedEffect(activity.volumeKeyEvents) {
        activity.volumeKeyEvents.collect { code ->
            if (code == KeyEvent.KEYCODE_VOLUME_DOWN) reference.view?.stepForward()
            else reference.view?.stepBackward()
        }
    }
    LaunchedEffect(activity.navKeyEvents, effectiveRtl) {
        activity.navKeyEvents.collect { code ->
            when (code) {
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> reference.view?.stepForward()
                KeyEvent.KEYCODE_PAGE_UP -> reference.view?.stepBackward()
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (effectiveRtl) reference.view?.stepBackward() else reference.view?.stepForward()
                KeyEvent.KEYCODE_DPAD_LEFT -> if (effectiveRtl) reference.view?.stepForward() else reference.view?.stepBackward()
            }
        }
    }

    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForeground()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    reference.view?.savePosition()
                    vm.onBackground()
                    vm.persist()
                }
                else -> {}
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            reference.view?.savePosition()
            vm.onBackground()
            vm.persist()
            lifecycle.lifecycle.removeObserver(observer)
        }
    }
    val modalActive = error != null || passwordRequired || showSettings || showContents ||
        showJump || searchOpen || pendingExternalUri != null || showModeMenu || showAiChat || showOpenRouterSettings || showReadAloud || translateText != null
    SideEffect {
        activity.volumeKeyNavEnabled = preferences.volumeKeyNavigation && document != null && !modalActive
        activity.keyboardNavEnabled = document != null && !modalActive
        val visible = controls || searchOpen || error != null || passwordRequired
        val lightBars = palette.isLight && (controls || searchOpen || error != null || passwordRequired)
        bars.isAppearanceLightStatusBars = lightBars
        bars.isAppearanceLightNavigationBars = lightBars
        if (reference.barsVisible != visible) {
            reference.barsVisible = visible
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsetsCompat.Type.systemBars()) else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootSize = it }
            .background(
                if (error != null || passwordRequired) Ink.Background
                else Color(PageThemeFilter.backdropColor(preferences.pageTheme)),
            ),
    ) {
        when {
            passwordRequired -> PasswordPromptScreen(
                title = bookTitle.ifBlank { t("Protected PDF", "PDF protegido") },
                error = passwordError,
                unlocking = unlocking,
                onUnlock = vm::unlockWithPassword,
                onBack = { activity.finish() },
            )
            error != null -> Column(Modifier.align(Alignment.Center).safeDrawingPadding().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t("Unable to open PDF", "No se puede abrir el PDF"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                Spacer(Modifier.height(14.dp))
                Text(error.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                TextButton({ activity.finish() }) { Text(t("Back to library", "Volver a la biblioteca")) }
            }
            document == null -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), color = Ink.Accent, strokeWidth = 2.dp)
            else -> {
                val loaded = document!!
                AndroidView(
                    factory = { ctx -> PdfReaderView(ctx).also { view ->
                        reference.view = view
                        view.onTap = {
                            if (activeHighlight != null || revealedCommentHighlight != null) {
                                activeHighlight = null
                                revealedCommentHighlight = null
                            } else {
                                controls = !controls
                            }
                        }
                        view.onPosition = { anchor, count, finished -> vm.position(anchor, count, finished, persistNow = false) }
                        view.onPositionSettled = { anchor, count, finished -> vm.position(anchor, count, finished, persistNow = true) }
                        view.onVisiblePagesChanged = { pages -> visiblePages = pages }
                        view.onLongPressPage = { page, pt ->
                            controls = false
                            activeHighlight = null
                            revealedCommentHighlight = null
                            vm.selectWord(page, pt)
                        }
                        view.onDragSelection = vm::updateSelection
                        view.onSelectionCleared = { selectionBounds = null; vm.clearSelection() }
                        view.onSelectionBoundsChanged = { bounds -> selectionBounds = bounds }
                        view.onHighlightTapped = { entity, bounds ->
                            controls = false
                            vm.clearSelection()
                            revealedCommentHighlight = null
                            activeHighlight = entity to bounds
                        }
                        view.onHighlightLongPressed = { entity, bounds ->
                            controls = false
                            vm.clearSelection()
                            activeHighlight = null
                            revealedCommentHighlight = entity to bounds
                        }
                        view.onDrawingStrokeFinished = { page, pts ->
                            vm.addDrawing(
                                page = page,
                                points = pts,
                                colorArgb = drawingColorPreview ?: vm.preferences.value.pdfDrawingColor,
                                strokeWidth = vm.preferences.value.pdfDrawingStrokeWidth,
                            )
                        }
                        view.onEraseDrawingStroke = { drawingId ->
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            vm.removeDrawing(drawingId)
                        }
                        view.onLinkTapped = { link ->
                            activeHighlight = null
                            revealedCommentHighlight = null
                            when (val target = link.target) {
                                is PdfLinkTarget.InternalPage -> {
                                    vm.recordReturnPoint(view.position(), destinationPage = target.page)
                                    view.jumpTo(target.page)
                                }
                                is PdfLinkTarget.ExternalUri -> {
                                    pendingExternalUri = target.uri
                                }
                            }
                        }
                        view.bind(
                            document = loaded.engine,
                            initial = ReadingAnchor(progress.page, progress.offset),
                            readingMode = effectiveMode,
                            crop = preferences.cropMargins,
                            theme = preferences.pageTheme,
                            isRtl = effectiveRtl,
                            tapZones = preferences.pdfTapZones,
                        )
                        view.setHighlightPalette(
                            accentColor = palette.accent.toArgb(),
                            warmColor = palette.warm.toArgb(),
                            onAccentColor = palette.onAccent.toArgb(),
                        )
                        view.setHighlights(highlights)
                        view.setDrawings(drawings)
                        view.setDrawingTool(
                            active = drawingMode,
                            eraser = drawingEraser,
                            colorArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                            strokeWidth = preferences.pdfDrawingStrokeWidth,
                        )
                    } },
                    update = { view ->
                        view.keepScreenOn = preferences.keepAwake
                        view.setHighlightPalette(
                            accentColor = palette.accent.toArgb(),
                            warmColor = palette.warm.toArgb(),
                            onAccentColor = palette.onAccent.toArgb(),
                        )
                        view.bind(
                            document = loaded.engine,
                            initial = ReadingAnchor(progress.page, progress.offset),
                            readingMode = effectiveMode,
                            crop = preferences.cropMargins,
                            theme = preferences.pageTheme,
                            isRtl = effectiveRtl,
                            tapZones = preferences.pdfTapZones,
                        )
                        view.setSearchResults(searchMatches, activeMatchIndex)
                        view.setHighlights(highlights)
                        view.setDrawings(drawings)
                        view.setDrawingTool(
                            active = drawingMode,
                            eraser = drawingEraser,
                            colorArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                            strokeWidth = preferences.pdfDrawingStrokeWidth,
                        )
                        view.setSelection(selection)
                    },
                    onRelease = { view ->
                        view.savePosition()
                        view.onPosition = null; view.onPositionSettled = null; view.onTap = null; view.onVisiblePagesChanged = null
                        view.onLongPressPage = null; view.onDragSelection = null; view.onSelectionCleared = null
                        view.onSelectionBoundsChanged = null; view.onLinkTapped = null; view.onHighlightTapped = null
                        view.onHighlightLongPressed = null; view.onDrawingStrokeFinished = null; view.onEraseDrawingStroke = null
                        if (reference.view === view) reference.view = null
                    },
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = modeOpacity.value }.windowInsetsPadding(WindowInsets.displayCutout),
                )
            }
        }

        // Brightness dimming filter overlay (non-touch-intercepting, matching Manga reader).
        val effectiveDimming = dimmingPreview ?: preferences.pdfDimming
        if (effectiveDimming > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = effectiveDimming.coerceIn(0f, 0.75f))))
        }

        // Subtle always-on mini-HUD (kept mounted while enabled so BroadcastReceiver isn't re-registered per tap)
        if (preferences.readerMiniHud && document != null && progress.pageCount > 0) {
            val miniProgress = when {
                isPaperMode -> "${currentScrubStep + 1}/$totalScrubSteps"
                effectiveMode == ReadingMode.DOUBLE_PAGE && activePages.size >= 2 ->
                    "${activePages.first() + 1}–${activePages.last() + 1}/${progress.pageCount}"
                else -> "${progress.page + 1}/${progress.pageCount}"
            }
            val lightPage = effectiveMode == ReadingMode.CONTINUOUS &&
                (preferences.pageTheme == PageTheme.ORIGINAL || preferences.pageTheme == PageTheme.SEPIA)
            ReaderMiniHud(
                progressText = miniProgress,
                visible = !controls && !searchOpen,
                contentColor = if (lightPage) Color(0xBB262B29) else Color(0xD6EAECE6),
                shadowColor = if (lightPage) Color(0x80FFFFFF) else Color(0xB3000000),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        // Top controls bar (normal or search mode)
        AnimatedVisibility(visible = (controls || searchOpen) && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.TopCenter)) {
            Surface(color = Ink.Background.copy(alpha = .95f)) {
                if (searchOpen) {
                    ReaderSearchBar(
                        state = vm.searchState,
                        searching = searching,
                        count = searchMatches.size,
                        activeIndex = activeMatchIndex,
                        onPrevious = vm::previousMatch,
                        onNext = vm::nextMatch,
                        onClose = { searchOpen = false; vm.clearSearch() },
                    )
                } else {
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ reference.view?.savePosition(); activity.finish() }) { Icon(Symbols.Back, t("Back to library", "Volver a la biblioteca"), tint = Ink.Text) }
                        Text(document?.book?.title.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), color = Ink.Text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val activeDrawColor = drawingColorPreview ?: preferences.pdfDrawingColor
                        IconButton(
                            onClick = {
                                reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                vm.clearSelection()
                                activeHighlight = null
                                revealedCommentHighlight = null
                                controls = false
                                drawingMode = true
                                drawingEraser = false
                            },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Symbols.Draw,
                                    contentDescription = t("Draw on page", "Dibujar en la página"),
                                    tint = if (drawingMode) Ink.Accent else Ink.Text,
                                    modifier = Modifier.size(20.dp),
                                )
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .offset(x = 2.dp, y = 2.dp)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(Color(DrawingColors.sanitizeColor(activeDrawColor))),
                                )
                            }
                        }
                        val bmDesc = t("Bookmark page", "Marcar página")
                        val bmState = if (isCurrentBookmarked) t("Bookmarked", "Marcada") else t("Not bookmarked", "Sin marcar")
                        IconButton(
                            onClick = {
                                reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                vm.toggleBookmark(activePages)
                            },
                            modifier = Modifier.semantics {
                                contentDescription = bmDesc
                                selected = isCurrentBookmarked
                                stateDescription = bmState
                            },
                        ) {
                            Icon(
                                Symbols.Bookmark,
                                contentDescription = null,
                                tint = if (isCurrentBookmarked) Ink.Warm else Ink.Muted,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton({ showContents = true }) {
                            Icon(Symbols.Toc, t("Contents and bookmarks", "Índice y marcadores"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                        }
                        IconButton({ searchOpen = true; controls = false }) {
                            Icon(Symbols.Search, t("Search in document", "Buscar en el documento"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                        }
                    }
                }
            }
        }

        // Minimal floating toolbar shown only while Drawing Mode is active
        AnimatedVisibility(
            visible = drawingMode && document != null,
            enter = fadeIn(tween(130)),
            exit = fadeOut(tween(110)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .statusBarsPadding()
                .padding(top = 10.dp),
        ) {
            val activeDrawColor = drawingColorPreview ?: preferences.pdfDrawingColor
            val canUndo = drawings.any { it.page in activePages } || drawings.isNotEmpty()
            ReaderDrawingBar(
                colorArgb = activeDrawColor,
                strokeWidth = preferences.pdfDrawingStrokeWidth,
                eraserActive = drawingEraser,
                canUndo = canUndo,
                onSelectPen = { drawingEraser = false },
                onSelectEraser = { drawingEraser = true },
                onSelectColor = { argb ->
                    drawingColorPreview = argb
                    vm.setDrawingColor(argb)
                },
                onSelectStrokeWidth = vm::setDrawingStrokeWidth,
                onUndo = {
                    reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.undoLastDrawing(activePages.firstOrNull())
                },
                onDone = {
                    drawingMode = false
                    drawingEraser = false
                },
            )
        }

        // Draggable text-anchored selection action pill (Highlight, Copy, Translate, Share, Find, AI)
        if (selection != null) {
            val activeHighlightColor = highlightColorPreview ?: preferences.pdfHighlightColor
            DraggableSelectionActionPill(
                selection = selection!!,
                bounds = selectionBounds,
                rootSize = rootSize,
                highlightColorArgb = activeHighlightColor,
                topClearancePx = with(LocalDensity.current) {
                    val statusTop = WindowInsets.statusBars.getTop(this)
                    statusTop + if (searchOpen || controls) 68.dp.roundToPx() else 16.dp.roundToPx()
                },
                bottomClearancePx = with(LocalDensity.current) {
                    WindowInsets.navigationBars.getBottom(this) + 18.dp.roundToPx()
                },
                onHighlight = { sel ->
                    reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.addHighlight(sel, activeHighlightColor)
                    vm.clearSelection()
                },
                onHighlightWithComment = { sel ->
                    reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val created = vm.addHighlight(sel, activeHighlightColor)
                    vm.clearSelection()
                    if (created != null) {
                        editingCommentHighlight = created
                    }
                },
                onTranslate = { selectedText ->
                    val cleaned = selectedText.replace(Regex("\\s+"), " ").trim()
                    vm.clearSelection()
                    controls = false
                    if (cleaned.isNotEmpty()) {
                        translateText = cleaned
                    }
                },
                onCopy = { selectedText ->
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(tr("Selected PDF text", "Texto del PDF seleccionado"), selectedText))
                    vm.clearSelection()
                    coroutineScope.launch { snackbar.showSnackbar(tr("Copied to clipboard", "Copiado al portapapeles")) }
                },
                onAskAi = { sel ->
                    vm.aiController.seedFromSelection(sel.text, pageOneBased = sel.page + 1)
                    vm.clearSelection()
                    controls = false
                    showAiChat = true
                },
                onDismiss = vm::clearSelection,
            )
        }

        // Contextual pill for tapping an existing saved highlight (recolor, copy, or remove)
        activeHighlight?.let { (hl, hlBounds) ->
            HighlightEditActionPill(
                highlight = hl,
                bounds = hlBounds,
                rootSize = rootSize,
                activePaletteColor = highlightColorPreview ?: preferences.pdfHighlightColor,
                topClearancePx = with(LocalDensity.current) {
                    WindowInsets.statusBars.getTop(this) + 16.dp.roundToPx()
                },
                bottomClearancePx = with(LocalDensity.current) {
                    WindowInsets.navigationBars.getBottom(this) + 18.dp.roundToPx()
                },
                onRecolor = { newColor ->
                    reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.updateHighlightColor(hl.id, newColor)
                },
                onEditComment = {
                    activeHighlight = null
                    editingCommentHighlight = hl
                },
                onCopy = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(tr("Highlighted PDF text", "Texto resaltado del PDF"), hl.text))
                    activeHighlight = null
                    coroutineScope.launch { snackbar.showSnackbar(tr("Copied to clipboard", "Copiado al portapapeles")) }
                },
                onDelete = {
                    reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.removeHighlight(hl.id)
                    activeHighlight = null
                },
                onDismiss = { activeHighlight = null },
            )
        }

        // Refined editorial dialogue card revealed when long-pressing a saved highlight
        revealedCommentHighlight?.let { (hl, hlBounds) ->
            HighlightCommentPopover(
                highlight = hl,
                bounds = hlBounds,
                rootSize = rootSize,
                topClearancePx = with(LocalDensity.current) {
                    WindowInsets.statusBars.getTop(this) + 16.dp.roundToPx()
                },
                bottomClearancePx = with(LocalDensity.current) {
                    WindowInsets.navigationBars.getBottom(this) + 18.dp.roundToPx()
                },
                onEdit = {
                    revealedCommentHighlight = null
                    editingCommentHighlight = hl
                },
                onDismiss = { revealedCommentHighlight = null },
            )
        }

        // Floating jump-back pill after following an internal PDF link, TOC entry, search match, or bookmark
        AnimatedVisibility(
            visible = returnAnchor != null && !controls && !searchOpen && selection == null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(100)),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
        ) {
            val prev = returnAnchor
            if (prev != null) {
                Surface(
                    color = Ink.Surface.copy(alpha = .96f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    shadowElevation = 4.dp,
                ) {
                    Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            reference.view?.jumpTo(prev.page, fraction = prev.fraction)
                            vm.clearReturnPoint()
                        }) {
                            Icon(Symbols.Back, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(t("Back to p. ${prev.page + 1}", "Volver a pág. ${prev.page + 1}"), color = Ink.Text, style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton({ vm.clearReturnPoint() }) {
                            Icon(Symbols.Close, t("Dismiss return", "Descartar volver"), Modifier.size(16.dp), tint = Ink.Muted)
                        }
                    }
                }
            }
        }

        // Bottom translucent HUD (matching Manga reader layout)
        AnimatedVisibility(visible = controls && !searchOpen && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.BottomCenter)) {
            val maxScrubIdx = (totalScrubSteps - 1).coerceAtLeast(0)
            val scrubbedStep = slider?.roundToInt()?.coerceIn(0, maxScrubIdx)
            val scrubbedPdfPage = scrubbedStep?.let { if (isPaperMode) PaperReadingLayout.pdfPageForSlot(it) else it }
            val scrubbedPaperPart = scrubbedStep?.let { if (isPaperMode) PaperReadingLayout.partForSlot(it) else 0 } ?: 0
            val activeTocSection = remember(toc, scrubbedPdfPage) {
                if (scrubbedPdfPage == null || toc.isEmpty()) null
                else toc.lastOrNull { it.page <= scrubbedPdfPage }?.title?.takeIf { it.isNotBlank() }
            }
            val pageLabel = remember(slider, progress.page, progress.pageCount, currentScrubStep, totalScrubSteps, activePages, effectiveMode) {
                when {
                    isPaperMode -> "${(slider?.roundToInt() ?: currentScrubStep) + 1} / $totalScrubSteps"
                    effectiveMode == ReadingMode.DOUBLE_PAGE && activePages.size >= 2 ->
                        "${activePages.first() + 1}–${activePages.last() + 1} / ${progress.pageCount}"
                    else -> "${(slider?.roundToInt() ?: progress.page) + 1} / ${progress.pageCount}"
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (scrubbedStep != null && totalScrubSteps > 1) {
                    val pct = (((scrubbedStep + 1).toFloat() / totalScrubSteps.toFloat()) * 100f).roundToInt()
                    Surface(
                        color = Ink.Surface.copy(alpha = .96f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(.5.dp, Ink.Line),
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    ) {
                        Column(
                            Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                if (isPaperMode) {
                                    t(
                                        "Page ${(scrubbedPdfPage ?: 0) + 1} · Part ${scrubbedPaperPart + 1}/4 · $pct%",
                                        "Página ${(scrubbedPdfPage ?: 0) + 1} · Parte ${scrubbedPaperPart + 1}/4 · $pct%",
                                    )
                                } else {
                                    t(
                                        "Page ${scrubbedStep + 1} of ${progress.pageCount} · $pct%",
                                        "Página ${scrubbedStep + 1} de ${progress.pageCount} · $pct%",
                                    )
                                },
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            if (activeTocSection != null) {
                                Text(
                                    activeTocSection,
                                    color = Ink.Text,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Surface(color = Ink.Background.copy(alpha = .95f), shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ showJump = true }) {
                                Text(pageLabel, color = Ink.Text, style = MaterialTheme.typography.labelLarge)
                            }
                            Spacer(Modifier.weight(1f))
                            if (aiState.hasConversation) {
                                IconButton(
                                    onClick = {
                                        controls = false
                                        showAiChat = true
                                    },
                                ) {
                                    Icon(
                                        Symbols.Sparkle,
                                        t("Reopen AI conversation", "Reabrir conversación de IA"),
                                        tint = Ink.Accent,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { showReadAloud = true },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Symbols.ReadAloud,
                                        t("Read aloud", "Leer en voz alta"),
                                        tint = if (readAloudState.isActive) Ink.Accent else Ink.Text,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    if (readAloudState.isActive) {
                                        Box(
                                            Modifier
                                                .align(Alignment.TopEnd)
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(Ink.Accent),
                                        )
                                    }
                                }
                            }
                            Box {
                                IconButton({ showModeMenu = true }) {
                                    Icon(
                                        when (effectiveMode) {
                                            ReadingMode.CONTINUOUS -> Symbols.Continuous
                                            ReadingMode.PAPER -> Symbols.Paper
                                            ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                                            else -> Symbols.Book
                                        },
                                        t("Reading mode: ${effectiveMode.localizedLabel()}", "Modo de lectura: ${effectiveMode.localizedLabel()}"),
                                        Modifier.size(20.dp),
                                        tint = Ink.Accent,
                                    )
                                }
                                DropdownMenu(
                                    expanded = showModeMenu,
                                    onDismissRequest = { showModeMenu = false },
                                    containerColor = Ink.Raised,
                                ) {
                                    ReadingMode.entries.forEach { choice ->
                                        val isSelected = choice == effectiveMode
                                        val autoTag = autoDoublePageActive && choice == ReadingMode.DOUBLE_PAGE
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(
                                                        choice.localizedLabel(),
                                                        color = if (isSelected) Ink.Accent else Ink.Text,
                                                    )
                                                    if (autoTag) {
                                                        Text(
                                                            t("Auto in landscape", "Automático en horizontal"),
                                                            color = Ink.Muted,
                                                            style = MaterialTheme.typography.labelSmall,
                                                        )
                                                    }
                                                }
                                            },
                                            trailingIcon = if (isSelected) {
                                                { Icon(Symbols.Check, null, Modifier.size(16.dp), tint = Ink.Accent) }
                                            } else null,
                                            onClick = {
                                                showModeMenu = false
                                                reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                if (autoDoublePageActive && choice != ReadingMode.DOUBLE_PAGE) {
                                                    vm.setDoublePageLandscape(false)
                                                }
                                                vm.changeMode(choice, reference.view?.position())
                                            },
                                        )
                                    }
                                }
                            }
                            IconButton({ showSettings = true }) {
                                Icon(Symbols.Settings, t("Reader settings", "Ajustes del lector"), tint = Ink.Text, modifier = Modifier.size(20.dp))
                            }
                        }
                        val sliderDirection = if (effectiveRtl) LayoutDirection.Rtl else LocalLayoutDirection.current
                        val pageDesc = t("Page", "Página")
                        val sliderMax = (totalScrubSteps - 1).coerceAtLeast(1).toFloat()
                        CompositionLocalProvider(LocalLayoutDirection provides sliderDirection) {
                            Slider(
                                value = (slider ?: currentScrubStep.toFloat()).coerceIn(0f, sliderMax),
                                onValueChange = { raw ->
                                    slider = raw
                                    val target = raw.roundToInt().coerceIn(0, maxScrubIdx)
                                    if (lastScrubbedPage != target) {
                                        lastScrubbedPage = target
                                        if (isPaperMode) {
                                            reference.view?.scrubTo(PaperReadingLayout.pdfPageForSlot(target), PaperReadingLayout.partForSlot(target))
                                        } else {
                                            reference.view?.scrubTo(target)
                                        }
                                    }
                                },
                                onValueChangeFinished = {
                                    val finalStep = (slider?.roundToInt() ?: lastScrubbedPage)?.coerceIn(0, maxScrubIdx)
                                    slider = null
                                    lastScrubbedPage = null
                                    if (finalStep != null) {
                                        if (isPaperMode) {
                                            reference.view?.finishScrub(PaperReadingLayout.pdfPageForSlot(finalStep), PaperReadingLayout.partForSlot(finalStep))
                                        } else {
                                            reference.view?.finishScrub(finalStep)
                                        }
                                    }
                                },
                                valueRange = 0f..sliderMax,
                                enabled = totalScrubSteps > 1,
                                thumb = { Box(Modifier.size(12.dp).background(if (totalScrubSteps > 1) Ink.Accent else Ink.Muted, CircleShape)) },
                                track = {
                                    val fraction = ((slider ?: currentScrubStep.toFloat()) / sliderMax).coerceIn(0f, 1f)
                                    Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line, CircleShape), contentAlignment = Alignment.CenterStart) {
                                        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Ink.Accent, CircleShape))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = pageDesc },
                            )
                        }
                        if (pageError) Text(t("Some pages could not be rendered. Try reopening the PDF.", "No se han podido mostrar algunas páginas. Prueba a volver a abrir el PDF."), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (returnAnchor != null && !controls) 70.dp else 16.dp))
    }

    if (showContents) {
        PdfContentsSheet(
            entries = toc,
            bookmarks = bookmarks,
            highlights = highlights,
            bookmarkedPages = bookmarkedPages,
            currentPage = progress.page,
            onSelectPage = { page ->
                showContents = false
                reference.view?.position()?.let { if (it.page != page) vm.recordReturnPoint(it, destinationPage = page) }
                reference.view?.jumpTo(page)
            },
            onSelectHighlight = { hl ->
                showContents = false
                reference.view?.position()?.let { if (it.page != hl.page) vm.recordReturnPoint(it, destinationPage = hl.page) }
                reference.view?.jumpToHighlight(hl)
            },
            onEditHighlightComment = { hl ->
                showContents = false
                editingCommentHighlight = hl
            },
            onRemoveBookmark = vm::removeBookmark,
            onRemoveHighlight = vm::removeHighlight,
            onDismiss = { showContents = false },
        )
    }

    editingCommentHighlight?.let { hl ->
        HighlightCommentEditorSheet(
            highlight = hl,
            onSave = { comment ->
                vm.updateHighlightComment(hl.id, comment)
                editingCommentHighlight = null
            },
            onRemoveComment = {
                vm.updateHighlightComment(hl.id, "")
                editingCommentHighlight = null
            },
            onDismiss = { editingCommentHighlight = null },
        )
    }

    if (showSettings) {
        PdfReaderSettingsSheet(
            mode = effectiveMode,
            prefs = preferences,
            dimming = (dimmingPreview ?: preferences.pdfDimming).coerceIn(0f, 0.75f),
            highlightColor = highlightColorPreview ?: preferences.pdfHighlightColor,
            drawingColor = drawingColorPreview ?: preferences.pdfDrawingColor,
            onMode = { choice ->
                reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (autoDoublePageActive && choice != ReadingMode.DOUBLE_PAGE) {
                    vm.setDoublePageLandscape(false)
                }
                vm.changeMode(choice, reference.view?.position())
            },
            onPageTheme = { choice ->
                reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                vm.changePageTheme(choice)
            },
            onHighlightColor = { argb ->
                highlightColorPreview = argb
                vm.setHighlightColor(argb)
            },
            onDrawingColor = { argb ->
                drawingColorPreview = argb
                vm.setDrawingColor(argb)
            },
            onDimmingChange = { dimmingPreview = it },
            onDimmingFinished = {
                val finalVal = dimmingPreview
                dimmingPreview = null
                if (finalVal != null) vm.setDimming(finalVal)
            },
            onTapZones = vm::setTapZones,
            onCropMargins = vm::setCropMargins,
            onDoublePageLandscape = vm::setDoublePageLandscape,
            onDoublePageRtl = vm::setDoublePageRtl,
            onKeepAwake = vm::setKeepAwake,
            dismiss = {
                dimmingPreview?.let(vm::setDimming)
                dimmingPreview = null
                highlightColorPreview?.let(vm::setHighlightColor)
                highlightColorPreview = null
                drawingColorPreview?.let(vm::setDrawingColor)
                drawingColorPreview = null
                showSettings = false
            },
        )
    }

    translateText?.let { initialQuery ->
        ReaderSheet(dismiss = { translateText = null }) {
            TranslationPanel(
                initialText = initialQuery,
                sourceLang = preferences.translateSourceLang,
                targetLang = preferences.translateTargetLang,
                onSourceLangChange = vm::setTranslateSourceLang,
                onTargetLangChange = vm::setTranslateTargetLang,
                onClose = { translateText = null },
                onCopied = {
                    coroutineScope.launch { snackbar.showSnackbar(tr("Translation copied", "Traducción copiada")) }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
            )
        }
    }

    pendingExternalUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingExternalUri = null },
            title = { Text(t("Open external link?", "¿Abrir enlace externo?")) },
            text = { Text(uri, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    pendingExternalUri = null
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
                        .onFailure { coroutineScope.launch { snackbar.showSnackbar(tr("No app found to open this link", "No se ha encontrado ninguna aplicación para abrir este enlace")) } }
                }) { Text(t("Open", "Abrir")) }
            },
            dismissButton = { TextButton({ pendingExternalUri = null }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }

    if (showJump) {
        var page by remember { mutableStateOf((progress.page + 1).toString()) }
        val valid = page.toIntOrNull()?.let { it in 1..progress.pageCount } == true
        val jump = {
            page.toIntOrNull()?.takeIf { it in 1..progress.pageCount }?.let { targetOneBased ->
                val targetZeroBased = targetOneBased - 1
                reference.view?.position()?.let { cur ->
                    if (cur.page != targetZeroBased) vm.recordReturnPoint(cur, destinationPage = targetZeroBased)
                }
                reference.view?.jumpTo(targetZeroBased)
                showJump = false
            }
        }
        AlertDialog(
            onDismissRequest = { showJump = false },
            title = { Text(t("Go to page", "Ir a la página")) },
            text = {
                OutlinedTextField(
                    value = page,
                    onValueChange = { page = it.filter(Char::isDigit).take(7) },
                    label = { Text(t("Page 1–${progress.pageCount}", "Página 1–${progress.pageCount}")) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { jump() }),
                )
            },
            confirmButton = { TextButton({ jump() }, enabled = valid) { Text(t("Go", "Ir")) } },
            dismissButton = { TextButton({ showJump = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }

    if (showReadAloud) {
        ReaderSheet(dismiss = { showReadAloud = false }) {
            Text(
                t("Read aloud", "Leer en voz alta"),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp),
            )
            ReadAloudPanel(
                state = readAloudState,
                isEpub = false,
                currentVisiblePageOrSection = progress.page,
                totalPagesOrSections = progress.pageCount,
                onStartDownload = vm.readAloudController::startDownload,
                onCancelDownload = vm.readAloudController::cancelDownload,
                onDeleteModel = vm.readAloudController::deleteModel,
                onTogglePlayPause = { vm.readAloudController.togglePlayPause(progress.page) },
                onStop = vm.readAloudController::stop,
                onSkipPrevious = { vm.readAloudController.skipPrevious(progress.page) },
                onSkipNext = { vm.readAloudController.skipNext(progress.page) },
                onSelectVoice = vm::setTtsVoice,
                onSelectLanguage = vm::setTtsLanguage,
                onSpeedChange = vm::setTtsSpeed,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp),
            )
        }
    }

    if (showAiChat) {
        ReaderSheet(dismiss = { showAiChat = false }, fixedHeight = true) {
            ReaderAiConversationPanel(
                state = aiState,
                config = openRouterConfig,
                bookTitle = document?.book?.title ?: bookTitle,
                currentPageZeroBased = progress.page,
                totalPages = progress.pageCount,
                isEpub = false,
                onDraftChange = vm.aiController::updateDraft,
                onSend = { vm.aiController.send(openRouterConfig, currentPageOneBased = progress.page + 1) },
                onStop = vm.aiController::stop,
                onResetContext = vm.aiController::resetContext,
                onAttachPages = vm::attachAiPages,
                onRemoveAttachment = vm.aiController::removeAttachment,
                onOpenSettings = { showOpenRouterSettings = true },
                onClose = { showAiChat = false },
                enterSends = false,
                modifier = Modifier.fillMaxSize().imePadding(),
            )
        }
    }

    if (showOpenRouterSettings) {
        OpenRouterSettingsSheet(
            config = openRouterConfig,
            onSave = vm::saveOpenRouterConfig,
            onClear = vm::clearOpenRouterConfig,
            dismiss = { showOpenRouterSettings = false },
        )
    }
}

@Composable
private fun PasswordPromptScreen(
    title: String,
    error: String?,
    unlocking: Boolean,
    onUnlock: (String) -> Unit,
    onBack: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val submit = {
        if (!unlocking && password.isNotEmpty()) onUnlock(password)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Ink.Background)
            .safeDrawingPadding()
            .imePadding()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = Ink.Surface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(.5.dp, Ink.Line),
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Ink.Raised,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Symbols.Lock, null, Modifier.size(22.dp), tint = Ink.Accent)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    t("Password required", "Se requiere contraseña"),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Ink.Text,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(t("PDF password", "Contraseña del PDF")) },
                    singleLine = true,
                    enabled = !unlocking,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }, enabled = !unlocking) {
                            Icon(
                                if (visible) Symbols.EyeOff else Symbols.Eye,
                                contentDescription = if (visible) t("Hide password", "Ocultar contraseña") else t("Show password", "Mostrar contraseña"),
                                modifier = Modifier.size(19.dp),
                                tint = Ink.Muted,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = Ink.Background.copy(alpha = .5f),
                        focusedContainerColor = Ink.Background.copy(alpha = .5f),
                        unfocusedBorderColor = Ink.Line,
                        focusedBorderColor = Ink.Accent,
                        unfocusedLabelColor = Ink.Muted,
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
                if (error != null) {
                    Text(
                        error,
                        color = Ink.Error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                }
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = submit,
                    enabled = !unlocking && password.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                ) {
                    if (unlocking) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.OnAccent)
                    } else {
                        Text(t("Unlock PDF", "Desbloquear PDF"))
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onBack, enabled = !unlocking) {
                    Text(t("Back to library", "Volver a la biblioteca"), color = Ink.Muted)
                }
            }
        }
    }
}

@Composable
private fun DraggableSelectionActionPill(
    selection: PdfSelection,
    bounds: RectF?,
    rootSize: IntSize,
    highlightColorArgb: Int,
    topClearancePx: Int,
    bottomClearancePx: Int,
    onHighlight: (PdfSelection) -> Unit,
    onHighlightWithComment: (PdfSelection) -> Unit,
    onTranslate: (String) -> Unit,
    onCopy: (String) -> Unit,
    onAskAi: (PdfSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 14.dp.roundToPx() }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }
    var dragOffset by remember(selection.page) { mutableStateOf(Offset.Zero) }
    val currentSelection by rememberUpdatedState(selection)

    val anchorOffset = remember(bounds, rootSize, pillSize, topClearancePx, bottomClearancePx) {
        val w = rootSize.width.coerceAtLeast(1)
        val h = rootSize.height.coerceAtLeast(1)
        val pw = pillSize.width.coerceAtLeast(with(density) { 260.dp.roundToPx() })
        val ph = pillSize.height.coerceAtLeast(with(density) { 46.dp.roundToPx() })
        val maxX = (w - pw - marginPx).coerceAtLeast(marginPx)
        val maxY = (h - ph - bottomClearancePx).coerceAtLeast(topClearancePx)
        if (bounds == null) {
            IntOffset(((w - pw) / 2).coerceIn(marginPx, maxX), topClearancePx)
        } else {
            val preferredX = (bounds.centerX() - pw / 2f).roundToInt().coerceIn(marginPx, maxX)
            val aboveY = (bounds.top - ph - gapPx).roundToInt()
            val belowY = (bounds.bottom + gapPx).roundToInt()
            val preferredY = when {
                aboveY >= topClearancePx -> aboveY
                belowY <= maxY -> belowY
                else -> aboveY.coerceIn(topClearancePx, maxY)
            }
            IntOffset(preferredX, preferredY)
        }
    }

    val clampedOffset = remember(anchorOffset, dragOffset, rootSize, pillSize, topClearancePx, bottomClearancePx) {
        val w = rootSize.width.coerceAtLeast(1)
        val h = rootSize.height.coerceAtLeast(1)
        val pw = pillSize.width.coerceAtLeast(1)
        val ph = pillSize.height.coerceAtLeast(1)
        val maxX = (w - pw - marginPx).coerceAtLeast(marginPx)
        val maxY = (h - ph - bottomClearancePx).coerceAtLeast(topClearancePx)
        IntOffset(
            x = (anchorOffset.x + dragOffset.x.roundToInt()).coerceIn(marginPx, maxX),
            y = (anchorOffset.y + dragOffset.y.roundToInt()).coerceIn(topClearancePx, maxY),
        )
    }

    val pillDesc = t("Selected text actions. Drag to move.", "Acciones del texto seleccionado. Arrastra para mover.")
    val maxPillWidthDp = with(density) { (rootSize.width - marginPx * 2).coerceAtLeast(220).toDp() }
    Surface(
        color = Ink.Surface.copy(alpha = .97f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(.75.dp, Ink.Line),
        shadowElevation = 6.dp,
        tonalElevation = 4.dp,
        modifier = Modifier
            .offset { clampedOffset }
            .widthIn(max = maxPillWidthDp)
            .onSizeChanged { pillSize = it }
            .pointerInput(selection.page) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    dragOffset += dragAmount
                }
            }
            .semantics { contentDescription = pillDesc },
    ) {
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(start = 7.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Symbols.Drag,
                contentDescription = t("Drag action bar", "Arrastrar barra de acciones"),
                modifier = Modifier.size(14.dp),
                tint = Ink.Muted.copy(alpha = .7f),
            )
            TextButton(
                onClick = { onHighlight(currentSelection) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Box(
                    Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(Color(PdfHighlightColors.sanitizeColor(highlightColorArgb)))
                        .border(0.8.dp, Ink.Text.copy(alpha = 0.5f), CircleShape),
                )
                Spacer(Modifier.width(4.dp))
                Text(t("Highlight", "Resaltar"), color = Ink.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            IconButton(onClick = { onHighlightWithComment(currentSelection) }, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Comment, t("Highlight and add comment", "Resaltar y añadir comentario"), Modifier.size(15.dp), tint = Ink.Accent)
            }
            IconButton(onClick = { onTranslate(currentSelection.text) }, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Translate, t("Translate", "Traducir"), Modifier.size(16.dp), tint = Ink.Accent)
            }
            IconButton(onClick = { onCopy(currentSelection.text) }, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Copy, t("Copy", "Copiar"), Modifier.size(15.dp), tint = Ink.Accent)
            }
            Spacer(Modifier.width(2.dp))
            Box(
                Modifier
                    .width(0.75.dp)
                    .height(20.dp)
                    .background(Ink.Line.copy(alpha = .7f)),
            )
            Row(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAskAi(currentSelection) }
                    .padding(horizontal = 9.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Symbols.Sparkle,
                    t("Ask AI", "Preguntar a la IA"),
                    Modifier.size(15.dp),
                    tint = Ink.Accent,
                )
                Text(
                    t("AI", "IA"),
                    color = Ink.Accent,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Close, t("Clear selection", "Quitar selección"), Modifier.size(15.dp), tint = Ink.Muted)
            }
        }
    }
}

@Composable
private fun HighlightEditActionPill(
    highlight: PdfHighlightEntity,
    bounds: RectF,
    rootSize: IntSize,
    activePaletteColor: Int,
    topClearancePx: Int,
    bottomClearancePx: Int,
    onRecolor: (Int) -> Unit,
    onEditComment: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 12.dp.roundToPx() }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }
    val cleanHighlightColor = PdfHighlightColors.sanitizeColor(highlight.colorArgb)
    val cleanPaletteColor = PdfHighlightColors.sanitizeColor(activePaletteColor)
    val swatchColors = remember(cleanPaletteColor) {
        val base = PdfHighlightColors.PRESETS.map { it.argb }
        if (cleanPaletteColor in base) base else listOf(cleanPaletteColor) + base.take(5)
    }

    val offset = remember(bounds, rootSize, pillSize, topClearancePx, bottomClearancePx) {
        val w = rootSize.width.coerceAtLeast(1)
        val h = rootSize.height.coerceAtLeast(1)
        val pw = pillSize.width.coerceAtLeast(with(density) { 260.dp.roundToPx() })
        val ph = pillSize.height.coerceAtLeast(with(density) { 48.dp.roundToPx() })
        val maxX = (w - pw - marginPx).coerceAtLeast(marginPx)
        val maxY = (h - ph - bottomClearancePx).coerceAtLeast(topClearancePx)
        val preferredX = (bounds.centerX() - pw / 2f).roundToInt().coerceIn(marginPx, maxX)
        val aboveY = (bounds.top - ph - gapPx).roundToInt()
        val belowY = (bounds.bottom + gapPx).roundToInt()
        val preferredY = when {
            aboveY >= topClearancePx -> aboveY
            belowY <= maxY -> belowY
            else -> aboveY.coerceIn(topClearancePx, maxY)
        }
        IntOffset(preferredX, preferredY)
    }

    Surface(
        color = Ink.Surface.copy(alpha = .97f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(.75.dp, Ink.Line),
        shadowElevation = 6.dp,
        tonalElevation = 4.dp,
        modifier = Modifier
            .offset { offset }
            .onSizeChanged { pillSize = it },
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            swatchColors.forEach { argb ->
                val active = argb == cleanHighlightColor
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (active) 2.dp else 0.8.dp, if (active) Ink.Text else Color.Black.copy(alpha = 0.25f), CircleShape)
                        .clickable { onRecolor(argb) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) {
                        Icon(Symbols.Check, null, Modifier.size(12.dp), tint = Color(0xFF121416))
                    }
                }
            }
            IconButton(onClick = onEditComment, modifier = Modifier.size(34.dp)) {
                Icon(
                    Symbols.Comment,
                    if (highlight.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                    Modifier.size(16.dp),
                    tint = if (highlight.comment.isNotBlank()) Ink.Accent else Ink.Text,
                )
            }
            if (highlight.text.isNotBlank()) {
                IconButton(onClick = onCopy, modifier = Modifier.size(34.dp)) {
                    Icon(Symbols.Copy, t("Copy", "Copiar"), Modifier.size(16.dp), tint = Ink.Accent)
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(Symbols.Delete, t("Remove highlight", "Eliminar resaltado"), Modifier.size(16.dp), tint = Ink.Error)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Close, t("Close", "Cerrar"), Modifier.size(15.dp), tint = Ink.Muted)
            }
        }
    }
}

@Composable
private fun HighlightCommentPopover(
    highlight: PdfHighlightEntity,
    bounds: RectF,
    rootSize: IntSize,
    topClearancePx: Int,
    bottomClearancePx: Int,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 14.dp.roundToPx() }
    val gapPx = with(density) { 12.dp.roundToPx() }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val accentColor = Color(PdfHighlightColors.sanitizeColor(highlight.colorArgb))

    val offset = remember(bounds, rootSize, cardSize, topClearancePx, bottomClearancePx) {
        val w = rootSize.width.coerceAtLeast(1)
        val h = rootSize.height.coerceAtLeast(1)
        val cw = cardSize.width.coerceAtLeast(with(density) { 260.dp.roundToPx() })
        val ch = cardSize.height.coerceAtLeast(with(density) { 104.dp.roundToPx() })
        val maxX = (w - cw - marginPx).coerceAtLeast(marginPx)
        val maxY = (h - ch - bottomClearancePx).coerceAtLeast(topClearancePx)
        val preferredX = (bounds.centerX() - cw / 2f).roundToInt().coerceIn(marginPx, maxX)
        val aboveY = (bounds.top - ch - gapPx).roundToInt()
        val belowY = (bounds.bottom + gapPx).roundToInt()
        val preferredY = when {
            aboveY >= topClearancePx -> aboveY
            belowY <= maxY -> belowY
            else -> aboveY.coerceIn(topClearancePx, maxY)
        }
        IntOffset(preferredX, preferredY)
    }

    val popoverDesc = t("Highlight comment", "Comentario del resaltado")
    Surface(
        color = Ink.Surface.copy(alpha = 0.98f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.75.dp, Ink.Line),
        shadowElevation = 8.dp,
        tonalElevation = 4.dp,
        modifier = Modifier
            .offset { offset }
            .widthIn(min = 236.dp, max = 320.dp)
            .onSizeChanged { cardSize = it }
            .semantics { contentDescription = popoverDesc },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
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
                IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Symbols.Edit,
                        if (highlight.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                        Modifier.size(15.dp),
                        tint = Ink.Accent,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Symbols.Close, t("Close", "Cerrar"), Modifier.size(15.dp), tint = Ink.Muted)
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Ink.Line.copy(alpha = 0.55f),
                thickness = 0.5.dp,
            )
            if (highlight.comment.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Box(
                            Modifier
                                .width(2.5.dp)
                                .fillMaxHeight()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(accentColor),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = highlight.comment,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Text,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = t("No comment yet", "Sin comentario todavía"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                    )
                    TextButton(
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(t("Add comment", "Añadir comentario"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun HighlightCommentEditorSheet(
    highlight: PdfHighlightEntity,
    onSave: (String) -> Unit,
    onRemoveComment: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(highlight.id) { mutableStateOf(highlight.comment) }
    val focusRequester = remember { FocusRequester() }
    val accentColor = Color(PdfHighlightColors.sanitizeColor(highlight.colorArgb))
    val hasExisting = highlight.comment.isNotBlank()

    LaunchedEffect(highlight.id) {
        runCatching { focusRequester.requestFocus() }
    }

    ReaderSheet(onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = if (hasExisting) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
            )
            if (highlight.text.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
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
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 2000) draft = it },
                placeholder = { Text(t("Write a comment or note…", "Escribe un comentario o nota…"), color = Ink.Muted) },
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Ink.Accent,
                    unfocusedBorderColor = Ink.Line,
                    focusedTextColor = Ink.Text,
                    unfocusedTextColor = Ink.Text,
                    cursorColor = Ink.Accent,
                    focusedContainerColor = Ink.Raised.copy(alpha = 0.55f),
                    unfocusedContainerColor = Ink.Raised.copy(alpha = 0.35f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasExisting) {
                    TextButton(onClick = onRemoveComment) {
                        Text(t("Remove", "Eliminar"), color = Ink.Error)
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

@Composable
private fun PdfReaderSettingsSheet(
    mode: ReadingMode,
    prefs: AppPreferences,
    dimming: Float,
    highlightColor: Int,
    drawingColor: Int,
    onMode: (ReadingMode) -> Unit,
    onPageTheme: (PageTheme) -> Unit,
    onHighlightColor: (Int) -> Unit,
    onDrawingColor: (Int) -> Unit,
    onDimmingChange: (Float) -> Unit,
    onDimmingFinished: () -> Unit,
    onTapZones: (Boolean) -> Unit,
    onCropMargins: (Boolean) -> Unit,
    onDoublePageLandscape: (Boolean) -> Unit,
    onDoublePageRtl: (Boolean) -> Unit,
    onKeepAwake: (Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf("display") }
    ReaderSheet(dismiss) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                t("Reader settings", "Ajustes del lector"),
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${mode.localizedLabel()} · ${prefs.pageTheme.localizedLabel()}",
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        EditorialEqualTabBar(
            tabs = listOf(
                EditorialTab("display", t("Display", "Vista")),
                EditorialTab("tools", t("Tools", "Herramientas")),
            ),
            selectedKey = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 18.dp, bottom = 24.dp),
        ) {
            if (tab == "display") {
                AndroidSettingsEyebrow(t("Reading mode", "Modo de lectura"))
                Spacer(Modifier.height(8.dp))
                ModePicker(mode, onMode)

                Spacer(Modifier.height(18.dp))
                AndroidSettingsEyebrow(t("Page appearance", "Aspecto de página"))
                Spacer(Modifier.height(8.dp))
                PageThemePicker(prefs.pageTheme, onPageTheme)

                Spacer(Modifier.height(18.dp))
                AndroidDimmingControlRow(
                    dimming = dimming,
                    onDimmingChange = onDimmingChange,
                    onDimmingFinished = onDimmingFinished,
                )

                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                ReaderSettingsSwitchRow(t("Crop white margins", "Recortar márgenes blancos"), t("Trim empty page borders while reading", "Recorta los bordes vacíos de la página al leer"), prefs.cropMargins, onCropMargins)
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(t("Double-page in landscape", "Doble página en horizontal"), t("Auto-pair pages side-by-side on wide screens", "Empareja páginas automáticamente en pantallas anchas"), prefs.pdfDoublePageLandscape, onDoublePageLandscape)
                if (mode == ReadingMode.DOUBLE_PAGE || prefs.pdfDoublePageLandscape) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                    ReaderSettingsSwitchRow(t("Right-to-left spreads", "Doble página de derecha a izquierda"), t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"), prefs.pdfDoublePageRtl, onDoublePageRtl)
                }
            } else {
                AndroidSettingsEyebrow(t("Annotations", "Anotaciones"))
                Spacer(Modifier.height(12.dp))
                HighlighterColorPicker(
                    selectedArgb = highlightColor,
                    onColorSelected = onHighlightColor,
                    title = t("Highlighter", "Resaltador"),
                )

                Spacer(Modifier.height(16.dp))
                DrawingColorPicker(
                    selectedArgb = drawingColor,
                    onColorSelected = onDrawingColor,
                    title = t("Drawing pen", "Lápiz de dibujo"),
                )

                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                AndroidSettingsEyebrow(t("Controls", "Controles"))
                Spacer(Modifier.height(4.dp))
                ReaderSettingsSwitchRow(t("Tap zones", "Zonas táctiles"), t("Tap left/right edges to turn pages", "Pulsa los bordes izquierdo o derecho para pasar página"), prefs.pdfTapZones, onTapZones)
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(t("Keep screen awake", "Mantener pantalla encendida"), t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"), prefs.keepAwake, onKeepAwake)
            }
        }
    }
}

@Composable
private fun ReaderSearchBar(
    state: TextFieldState,
    searching: Boolean,
    count: Int,
    activeIndex: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val searchPlaceholder = t("Search in document", "Buscar en el documento")
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 6.dp, end = 6.dp).heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Symbols.Close, t("Close search", "Cerrar búsqueda"), tint = Ink.Text, modifier = Modifier.size(20.dp)) }
        BasicTextField(
            state = state,
            modifier = Modifier.weight(1f).focusRequester(focusRequester).padding(vertical = 12.dp).semantics { contentDescription = searchPlaceholder },
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
            cursorBrush = SolidColor(Ink.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = {
                focusManager.clearFocus()
                if (count > 0) onNext()
            },
            decorator = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (state.text.isEmpty()) Text(searchPlaceholder, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    inner()
                }
            },
        )
        if (searching) {
            if (count > 0) {
                Text(
                    "${activeIndex + 1}/$count…",
                    color = Ink.Muted,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(16.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
        } else if (state.text.isNotBlank()) {
            Text(
                if (count > 0) "${activeIndex + 1}/$count" else "0",
                color = Ink.Muted,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        IconButton(onPrevious, enabled = count >= 1) {
            Icon(Symbols.Up, t("Previous match", "Coincidencia anterior"), tint = if (count >= 1) Ink.Text else Ink.Muted.copy(alpha = .4f), modifier = Modifier.size(20.dp))
        }
        IconButton(onNext, enabled = count >= 1) {
            Icon(Symbols.Down, t("Next match", "Siguiente coincidencia"), tint = if (count >= 1) Ink.Text else Ink.Muted.copy(alpha = .4f), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun PdfContentsSheet(
    entries: List<TocEntry>,
    bookmarks: List<PdfBookmarkEntity>,
    highlights: List<PdfHighlightEntity>,
    bookmarkedPages: Set<Int>,
    currentPage: Int,
    onSelectPage: (Int) -> Unit,
    onSelectHighlight: (PdfHighlightEntity) -> Unit,
    onEditHighlightComment: (PdfHighlightEntity) -> Unit,
    onRemoveBookmark: (Int) -> Unit,
    onRemoveHighlight: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by rememberSaveable(entries.isNotEmpty()) { mutableStateOf(if (entries.isNotEmpty()) "toc" else "bookmarks") }
    val activeTocIdx = remember(entries, currentPage) { entries.indexOfLast { it.page <= currentPage } }

    ReaderSheet(onDismiss, fixedHeight = entries.isNotEmpty() || highlights.isNotEmpty()) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            val sheetTabs = buildList {
                if (entries.isNotEmpty()) {
                    add(EditorialTab("toc", t("Contents", "Índice")))
                }
                add(EditorialTab("bookmarks", t("Bookmarks", "Marcadores"), count = bookmarks.size.takeIf { it > 0 }))
                add(EditorialTab("highlights", t("Highlights", "Resaltados"), count = highlights.size.takeIf { it > 0 }))
            }
            EditorialEqualTabBar(
                tabs = sheetTabs,
                selectedKey = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(bottom = 8.dp),
            )

            if (tab == "toc" && entries.isNotEmpty()) {
                val tocListState = rememberLazyListState(
                    initialFirstVisibleItemIndex = (activeTocIdx - 2).coerceIn(0, (entries.lastIndex).coerceAtLeast(0)),
                )
                LazyColumn(state = tocListState, modifier = Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                    itemsIndexed(entries, key = { idx, item -> "$idx:${item.page}:${item.title}" }, contentType = { _, _ -> "toc" }) { idx, entry ->
                        val current = idx == activeTocIdx
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelectPage(entry.page) }
                                .padding(start = (entry.depth.coerceIn(0, 4) * 16).dp, top = 14.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                entry.title,
                                Modifier.weight(1f).padding(end = 12.dp),
                                color = if (current) Ink.Accent else Ink.Text,
                                style = if (entry.depth == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.page in bookmarkedPages) {
                                Icon(Symbols.Bookmark, null, Modifier.size(15.dp).padding(end = 4.dp), tint = Ink.Warm)
                            }
                            Text(
                                (entry.page + 1).toString(),
                                color = if (current) Ink.Accent else Ink.Muted,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            } else if (tab == "highlights") {
                if (highlights.isEmpty()) {
                    Text(
                        t(
                            "No highlights yet. Long-press text in the PDF and tap Highlight to save passages locally.",
                            "Todavía no hay resaltados. Mantén pulsado texto en el PDF y pulsa Resaltar para guardar pasajes localmente.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
                    )
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                        items(highlights, key = { "hl:${it.id}" }, contentType = { "highlight" }) { hl ->
                            val current = hl.page == currentPage
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectHighlight(hl) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .width(4.dp)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color(PdfHighlightColors.sanitizeColor(hl.colorArgb))),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        hl.text.ifBlank { t("Highlighted passage", "Pasaje resaltado") },
                                        color = if (current) Ink.Accent else Ink.Text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (hl.comment.isNotBlank()) {
                                        Spacer(Modifier.height(3.dp))
                                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Icon(
                                                Symbols.Comment,
                                                null,
                                                Modifier.padding(top = 2.dp).size(12.dp),
                                                tint = Ink.Accent,
                                            )
                                            Text(
                                                hl.comment,
                                                color = Ink.Text.copy(alpha = 0.85f),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Text(
                                        t("Page ${hl.page + 1}", "Página ${hl.page + 1}"),
                                        color = Ink.Muted,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                IconButton(onClick = { onEditHighlightComment(hl) }) {
                                    Icon(
                                        Symbols.Comment,
                                        if (hl.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                                        Modifier.size(16.dp),
                                        tint = if (hl.comment.isNotBlank()) Ink.Accent else Ink.Muted,
                                    )
                                }
                                IconButton(onClick = { onRemoveHighlight(hl.id) }) {
                                    Icon(Symbols.Close, t("Remove highlight", "Quitar resaltado"), Modifier.size(17.dp), tint = Ink.Muted)
                                }
                            }
                            HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                        }
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Text(
                        t(
                            "No bookmarks yet. Tap the bookmark icon in the top bar to save a page.",
                            "Todavía no hay marcadores. Pulsa el icono de marcador en la barra superior para guardar una página.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
                    )
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                        items(bookmarks, key = { "bm:${it.page}" }, contentType = { "bookmark" }) { bookmark ->
                            val current = bookmark.page == currentPage
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectPage(bookmark.page) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Symbols.Bookmark, null, Modifier.size(18.dp), tint = Ink.Warm)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        t("Page ${bookmark.page + 1}", "Página ${bookmark.page + 1}"),
                                        color = if (current) Ink.Accent else Ink.Text,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    if (bookmark.label.isNotBlank()) {
                                        Text(
                                            bookmark.label,
                                            color = Ink.Muted,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(onClick = { onRemoveBookmark(bookmark.page) }) {
                                    Icon(Symbols.Close, t("Remove bookmark on page ${bookmark.page + 1}", "Quitar marcador de la página ${bookmark.page + 1}"), Modifier.size(17.dp), tint = Ink.Muted)
                                }
                            }
                            HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                        }
                    }
                }
            }
        }
    }
}
