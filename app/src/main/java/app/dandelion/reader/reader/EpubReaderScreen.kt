package app.dandelion.reader.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.ai.ReaderAiConversationPanel
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.localizedLabel
import app.dandelion.reader.epub.*
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.translate.TranslationPanel
import app.dandelion.reader.tts.ReadAloudPanel
import app.dandelion.reader.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Loads and caches custom `.ttf`/`.otf` [FontFamily] instances on Android.
 */
object AndroidCustomFontLoader {
    private val cache = ConcurrentHashMap<String, FontFamily>()

    fun fontsDir(context: Context): File = File(context.filesDir, "fonts").apply { mkdirs() }

    fun validate(file: File): Boolean = runCatching {
        Typeface.createFromFile(file) != null
    }.getOrDefault(false)

    fun load(file: File): FontFamily? {
        if (!file.isFile || file.length() <= 12) return null
        val key = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        cache[key]?.let { return it }
        return runCatching {
            // Validate first so corrupt font files never crash Compose's font resolver.
            Typeface.createFromFile(file)
            // Passing a single Normal FileFont lets Compose's FontSynthesis.All synthesize
            // bold headings and italic blockquotes cleanly on API 28+.
            val family = FontFamily(Font(file = file, weight = FontWeight.Normal, style = FontStyle.Normal))
            cache[key] = family
            family
        }.getOrNull()
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "custom-font.ttf" } ?: "custom-font.ttf"
    }
}

/**
 * Unified Android EPUB Reader inside [ReaderActivity], sharing the exact top bar, bottom HUD,
 * mode dropdown, scrub preview bubble, Mini-HUD, return pill, contents sheet, and settings sheet
 * styling with the Android PDF reader, plus custom `.ttf` font import and typography controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidEpubReaderScreen(
    activity: ReaderActivity,
    vm: ReaderViewModel,
    doc: EpubReaderDocument,
) {
    val progress by vm.progress.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val highlights by vm.highlights.collectAsStateWithLifecycle()
    val drawings by vm.drawings.collectAsStateWithLifecycle()
    val openRouterConfig by vm.openRouterConfig.collectAsStateWithLifecycle()
    val aiState by vm.aiState.collectAsStateWithLifecycle()
    val readAloudState by vm.readAloudState.collectAsStateWithLifecycle()
    val readAloudPageReq by vm.readAloudPageRequest.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val appPalette = LocalAppPalette.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 48)
    val coroutineScope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val fontsDir = remember(context) { AndroidCustomFontLoader.fontsDir(context) }
    var customFonts by remember(fontsDir) { mutableStateOf(EpubCustomFonts.listCustomFonts(fontsDir)) }

    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val epubModes = remember { listOf(ReadingMode.CONTINUOUS, ReadingMode.BOOK, ReadingMode.DOUBLE_PAGE) }
    val normalizedMode = if (mode == ReadingMode.PAPER) ReadingMode.BOOK else mode
    val autoDoublePage = isLandscape && preferences.pdfDoublePageLandscape && normalizedMode == ReadingMode.BOOK
    val effectiveMode = if (autoDoublePage) ReadingMode.DOUBLE_PAGE else normalizedMode
    val paired = effectiveMode == ReadingMode.DOUBLE_PAGE
    val isRtl = (effectiveMode == ReadingMode.DOUBLE_PAGE && preferences.pdfDoublePageRtl) ||
        (doc.epub.rtl && normalizedMode != ReadingMode.BOOK)

    val resolvedCustomFile = remember(preferences.epubFontFamily, customFonts, fontsDir) {
        EpubCustomFonts.resolveStoredFontFile(preferences.epubFontFamily, fontsDir)
    }
    val resolvedCustomFamily = remember(resolvedCustomFile) {
        resolvedCustomFile?.let { AndroidCustomFontLoader.load(it) }
    }
    val typography = remember(
        preferences.epubFontFamily,
        resolvedCustomFamily,
        preferences.epubFontSizeSp,
        preferences.epubLineHeight,
        preferences.epubMargins,
        preferences.epubJustify,
    ) {
        val customKey = EpubCustomFonts.customFileNameOrNull(preferences.epubFontFamily)?.takeIf { resolvedCustomFamily != null }
        EpubTypography(
            fontFamily = EpubFontFamily.fromStored(preferences.epubFontFamily),
            customFontFamily = resolvedCustomFamily,
            customFontKey = customKey,
            fontSizeSp = preferences.epubFontSizeSp,
            lineHeightMultiplier = preferences.epubLineHeight,
            marginLevel = preferences.epubMargins,
            justify = preferences.epubJustify,
        )
    }
    val palette = remember(preferences.pageTheme) { EpubThemeColors.palette(preferences.pageTheme) }

    var controls by rememberSaveable { mutableStateOf(false) }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showReadAloud by rememberSaveable { mutableStateOf(false) }
    var showAiChat by rememberSaveable { mutableStateOf(false) }
    var showOpenRouterSettings by rememberSaveable { mutableStateOf(false) }
    var showModeMenu by remember { mutableStateOf(false) }
    var showJump by rememberSaveable { mutableStateOf(false) }
    var contentsTab by rememberSaveable { mutableStateOf(0) } // 0 = TOC, 1 = Bookmarks, 2 = Highlights
    var dimmingPreview by remember { mutableStateOf<Float?>(null) }
    var highlightColorPreview by remember { mutableStateOf<Int?>(null) }
    var drawingColorPreview by remember { mutableStateOf<Int?>(null) }
    var drawingMode by rememberSaveable { mutableStateOf(false) }
    var drawingEraser by rememberSaveable { mutableStateOf(false) }
    var epubSelection by remember { mutableStateOf<EpubTextSelection?>(null) }
    var activeHighlight by remember { mutableStateOf<PdfHighlightEntity?>(null) }
    var editingCommentHighlight by remember { mutableStateOf<PdfHighlightEntity?>(null) }
    var translateText by rememberSaveable { mutableStateOf<String?>(null) }
    var scrubProgress by remember { mutableStateOf<Float?>(null) }

    var sectionIndex by remember { mutableStateOf(progress.page.coerceIn(0, (doc.epub.sectionCount - 1).coerceAtLeast(0))) }
    var targetFraction by remember { mutableStateOf(progress.offset.coerceIn(0f, 1f)) }
    var pendingAnchor by remember { mutableStateOf<String?>(null) }
    var pendingBlockIndex by remember { mutableStateOf<Int?>(null) }
    var pendingStartAtEnd by remember { mutableStateOf(false) }
    var pageInSection by remember { mutableStateOf(0) }
    var currentSection by remember(doc.epub) { mutableStateOf<EpubSection?>(null) }
    var returnPosition by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    var activeFootnote by remember { mutableStateOf<EpubFootnote?>(null) }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<EpubSearchMatch>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val imageCache = remember(doc.epub) { HashMap<String, ImageBitmap>() }
    val continuousListState = rememberLazyListState()

    val pickFontLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val fileName = AndroidCustomFontLoader.queryDisplayName(context, uri)
            val result = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    EpubCustomFonts.importFont(
                        source = stream,
                        originalFileName = fileName,
                        fontsDir = fontsDir,
                        validator = AndroidCustomFontLoader::validate,
                    )
                } ?: Result.failure(IllegalArgumentException(tr("Could not read selected file.", "No se pudo leer el archivo seleccionado.")))
            }
            result.onSuccess { entry ->
                customFonts = withContext(Dispatchers.IO) { EpubCustomFonts.listCustomFonts(fontsDir) }
                vm.setEpubFontFamily(EpubCustomFonts.storedKey(entry.fileName))
                snackbar.showSnackbar(tr("Font applied: ${entry.displayName}", "Fuente aplicada: ${entry.displayName}"))
            }.onFailure { err ->
                snackbar.showSnackbar(err.message ?: tr("Invalid .ttf font file.", "Archivo de fuente .ttf no válido."))
            }
        }
    }

    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    val modalActive = showSettings || showContents || showSearch || showJump || showModeMenu || activeFootnote != null || showAiChat || showOpenRouterSettings || showReadAloud || translateText != null || editingCommentHighlight != null
    SideEffect {
        activity.volumeKeyNavEnabled = preferences.volumeKeyNavigation && !modalActive
        activity.keyboardNavEnabled = !modalActive
        val lightPage = preferences.pageTheme == PageTheme.ORIGINAL || preferences.pageTheme == PageTheme.SEPIA
        val lightBars = if (controls) appPalette.isLight else lightPage
        bars.isAppearanceLightStatusBars = lightBars
        bars.isAppearanceLightNavigationBars = lightBars
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controls) bars.show(WindowInsetsCompat.Type.systemBars())
        else bars.hide(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    LaunchedEffect(preferences.keepAwake) {
        if (preferences.keepAwake) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    LaunchedEffect(readAloudPageReq) {
        val target = readAloudPageReq ?: return@LaunchedEffect
        vm.consumeReadAloudPageRequest()
        if (target != sectionIndex && target in 0 until doc.epub.sectionCount) {
            sectionIndex = target
            targetFraction = 0f
            pageInSection = 0
            pendingAnchor = null
            pendingBlockIndex = null
            pendingStartAtEnd = false
        }
    }

    LaunchedEffect(doc.epub, sectionIndex) {
        val sec = withContext(Dispatchers.IO) { runCatching { doc.epub.section(sectionIndex) }.getOrNull() }
        currentSection = sec
        if (effectiveMode == ReadingMode.CONTINUOUS && sec != null) {
            val targetIdx = when {
                pendingAnchor != null -> sec.anchors[pendingAnchor] ?: 0
                pendingBlockIndex != null -> pendingBlockIndex!!.coerceIn(0, (sec.blocks.size - 1).coerceAtLeast(0))
                pendingStartAtEnd -> (sec.blocks.size - 1).coerceAtLeast(0)
                targetFraction > 0f && sec.blocks.isNotEmpty() ->
                    (targetFraction * (sec.blocks.size - 1)).roundToInt().coerceIn(0, sec.blocks.lastIndex)
                else -> 0
            }
            pendingAnchor = null
            pendingBlockIndex = null
            pendingStartAtEnd = false
            continuousListState.scrollToItem(targetIdx)
        }
    }

    var measuredColumnSize by remember { mutableStateOf(IntSize.Zero) }
    val marginHorizontalDp = when (typography.clampedMarginLevel) {
        0 -> 14.dp
        2 -> 34.dp
        else -> 22.dp
    }

    val columnDimsPx = remember(measuredColumnSize, viewportSize, paired, marginHorizontalDp, density) {
        if (measuredColumnSize.width >= 100 && measuredColumnSize.height >= 100) {
            measuredColumnSize.width to measuredColumnSize.height
        } else if (viewportSize.width <= 0 || viewportSize.height <= 0) {
            0 to 0
        } else {
            val padX = with(density) { marginHorizontalDp.roundToPx() }
            val padY = with(density) { 96.dp.roundToPx() }
            val colW = if (paired) {
                ((viewportSize.width - padX * 4 - with(density) { 10.dp.roundToPx() }) / 2).coerceAtLeast(140)
            } else {
                (viewportSize.width - padX * 2).coerceAtLeast(180)
            }
            val colH = (viewportSize.height - padY).coerceAtLeast(180)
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

    LaunchedEffect(currentSection, pages) {
        val sec = currentSection ?: return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect
        val resolved = when {
            pendingStartAtEnd -> {
                pendingStartAtEnd = false
                if (paired && pages.size >= 2) (pages.lastIndex / 2) * 2 else pages.lastIndex
            }
            pendingAnchor != null -> {
                val bIdx = sec.anchors[pendingAnchor] ?: 0
                pendingAnchor = null
                EpubPaginator.pageIndexForBlock(pages, bIdx)
            }
            pendingBlockIndex != null -> {
                val bIdx = pendingBlockIndex!!
                pendingBlockIndex = null
                EpubPaginator.pageIndexForBlock(pages, bIdx)
            }
            else -> EpubPaginator.pageIndexForFraction(pages, targetFraction)
        }
        pageInSection = if (paired) (resolved / 2) * 2 else resolved.coerceIn(0, pages.lastIndex)
    }

    val currentSectionFraction = remember(effectiveMode, pages, pageInSection, continuousListState.firstVisibleItemIndex, currentSection) {
        if (effectiveMode == ReadingMode.CONTINUOUS) {
            val total = (currentSection?.blocks?.size ?: 1).coerceAtLeast(1)
            if (total <= 1) 0f
            else (continuousListState.firstVisibleItemIndex.toFloat() / (total - 1)).coerceIn(0f, 1f)
        } else {
            EpubPaginator.fractionForPage(pages, pageInSection)
        }
    }

    LaunchedEffect(sectionIndex, currentSectionFraction) {
        targetFraction = currentSectionFraction
        val overall = doc.epub.overallProgress(sectionIndex, currentSectionFraction)
        val finished = overall >= 0.985f || (sectionIndex >= doc.epub.sectionCount - 1 && currentSectionFraction >= 0.9f)
        vm.position(
            anchor = ReadingAnchor(page = sectionIndex, fraction = currentSectionFraction),
            count = doc.epub.sectionCount,
            finished = finished,
            persistNow = true,
        )
    }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForeground()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    vm.onBackground()
                    vm.persist()
                }
                else -> {}
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    fun jumpToTarget(targetSec: Int, fraction: Float = 0f, anchor: String? = null, blockIdx: Int? = null, recordReturn: Boolean = false) {
        val clamped = targetSec.coerceIn(0, (doc.epub.sectionCount - 1).coerceAtLeast(0))
        if (recordReturn && (clamped != sectionIndex || abs(fraction - currentSectionFraction) > 0.08f)) {
            returnPosition = sectionIndex to currentSectionFraction
        }
        pendingAnchor = anchor?.takeIf { it.isNotBlank() }
        pendingBlockIndex = blockIdx
        pendingStartAtEnd = false
        targetFraction = fraction.coerceIn(0f, 1f)
        if (clamped == sectionIndex) {
            val sec = currentSection
            if (sec != null && effectiveMode != ReadingMode.CONTINUOUS && pages.isNotEmpty()) {
                val p = when {
                    !anchor.isNullOrBlank() -> EpubPaginator.pageIndexForBlock(pages, sec.anchors[anchor] ?: 0)
                    blockIdx != null -> EpubPaginator.pageIndexForBlock(pages, blockIdx)
                    else -> EpubPaginator.pageIndexForFraction(pages, fraction)
                }
                pageInSection = if (paired) (p / 2) * 2 else p
                pendingAnchor = null
                pendingBlockIndex = null
            } else if (sec != null && effectiveMode == ReadingMode.CONTINUOUS) {
                val idx = when {
                    !anchor.isNullOrBlank() -> sec.anchors[anchor] ?: 0
                    blockIdx != null -> blockIdx.coerceIn(0, (sec.blocks.size - 1).coerceAtLeast(0))
                    else -> (fraction * (sec.blocks.size - 1).coerceAtLeast(0)).roundToInt()
                }
                coroutineScope.launch { continuousListState.scrollToItem(idx) }
                pendingAnchor = null
                pendingBlockIndex = null
            }
        } else {
            sectionIndex = clamped
        }
    }

    fun stepPage(delta: Int) {
        if (effectiveMode == ReadingMode.CONTINUOUS) {
            val nextSec = (sectionIndex + delta).coerceIn(0, doc.epub.sectionCount - 1)
            if (nextSec != sectionIndex) jumpToTarget(nextSec, 0f)
            return
        }
        val step = if (paired) 2 else 1
        val next = pageInSection + delta * step
        when {
            next in pages.indices -> pageInSection = if (paired) (next / 2) * 2 else next
            delta > 0 && sectionIndex < doc.epub.sectionCount - 1 -> {
                pendingStartAtEnd = false
                targetFraction = 0f
                sectionIndex += 1
            }
            delta < 0 && sectionIndex > 0 -> {
                pendingStartAtEnd = true
                targetFraction = 1f
                sectionIndex -= 1
            }
        }
    }

    fun handleLinkClick(href: String, isNoteRef: Boolean, label: String) {
        if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(href))) }
            return
        }
        if (isNoteRef) {
            val note = doc.epub.resolveFootnote(href, label)
            if (note != null) {
                activeFootnote = note
                return
            }
        }
        doc.epub.target(href)?.let { target ->
            jumpToTarget(target.section, anchor = target.fragment, recordReturn = true)
        }
    }

    LaunchedEffect(activity.volumeKeyEvents) {
        activity.volumeKeyEvents.collect { code ->
            if (code == KeyEvent.KEYCODE_VOLUME_DOWN) stepPage(1)
            else stepPage(-1)
        }
    }
    LaunchedEffect(activity.navKeyEvents, isRtl) {
        activity.navKeyEvents.collect { code ->
            when (code) {
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> stepPage(1)
                KeyEvent.KEYCODE_PAGE_UP -> stepPage(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> stepPage(if (isRtl) -1 else 1)
                KeyEvent.KEYCODE_DPAD_LEFT -> stepPage(if (isRtl) 1 else -1)
            }
        }
    }

    LaunchedEffect(highlights) {
        activeHighlight?.let { cur ->
            activeHighlight = highlights.firstOrNull { it.id == cur.id }
        }
        editingCommentHighlight?.let { cur ->
            editingCommentHighlight = highlights.firstOrNull { it.id == cur.id } ?: cur
        }
    }

    LaunchedEffect(sectionIndex, pageInSection) {
        epubSelection = null
        activeHighlight = null
    }

    BackHandler(enabled = translateText != null || editingCommentHighlight != null || drawingMode || epubSelection != null || activeHighlight != null || activeFootnote != null || showSearch || showContents || showSettings) {
        when {
            translateText != null -> translateText = null
            editingCommentHighlight != null -> editingCommentHighlight = null
            drawingMode -> { drawingMode = false; drawingEraser = false }
            epubSelection != null -> epubSelection = null
            activeHighlight != null -> activeHighlight = null
            activeFootnote != null -> activeFootnote = null
            showSearch -> showSearch = false
            showContents -> showContents = false
            showSettings -> showSettings = false
        }
    }

    val chapterTitle = remember(doc.epub, sectionIndex) { doc.epub.chapterTitleFor(sectionIndex) }
    val overallProgress = remember(doc.epub, sectionIndex, currentSectionFraction) {
        doc.epub.overallProgress(sectionIndex, currentSectionFraction)
    }
    val overallPercent = (overallProgress * 100f).roundToInt().coerceIn(0, 100)
    val isCurrentBookmarked = bookmarks.any { it.page == sectionIndex }
    val sectionHighlights = remember(highlights, sectionIndex) { highlights.filter { it.page == sectionIndex } }
    val darkPage = preferences.pageTheme == PageTheme.DARK || preferences.pageTheme == PageTheme.NIGHT
    val pageFractionTolerance = remember(effectiveMode, pages.size, paired) {
        if (effectiveMode == ReadingMode.CONTINUOUS || pages.size <= 1) 1f
        else (if (paired) 1.05f else 0.51f) / (pages.size - 1).coerceAtLeast(1)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBackground),
    ) {
        // Reading Canvas (respects status/nav/cutout insets cleanly while full-bleed background fills edge-to-edge)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout)
                .onSizeChanged { viewportSize = it },
        ) {
            val sec = currentSection
            val selectionBgColor = Ink.Accent.copy(alpha = 0.30f)
            if (sec == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), color = Ink.Accent, strokeWidth = 2.dp)
            } else if (effectiveMode == ReadingMode.CONTINUOUS) {
                LazyColumn(
                    state = continuousListState,
                    contentPadding = PaddingValues(horizontal = marginHorizontalDp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures {
                                if (epubSelection != null || activeHighlight != null) {
                                    epubSelection = null
                                    activeHighlight = null
                                } else {
                                    controls = !controls
                                }
                            }
                        },
                ) {
                    if (sectionIndex > 0) {
                        item(key = "prev_ch") {
                            TextButton(onClick = { jumpToTarget(sectionIndex - 1, 0f) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Symbols.Back, null, tint = palette.link, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(t("Previous chapter", "Capítulo anterior"), color = palette.link)
                            }
                        }
                    }
                    itemsIndexed(sec.blocks, key = { idx, _ -> "b_${sec.index}_$idx" }) { idx, block ->
                        AndroidEpubBlockView(
                            block = block,
                            textKey = "c_${sec.index}_$idx",
                            sectionIndex = sectionIndex,
                            book = doc.epub,
                            imageCache = imageCache,
                            typography = typography,
                            palette = palette,
                            searchQuery = searchQuery,
                            savedHighlights = sectionHighlights,
                            darkPage = darkPage,
                            activeSelection = epubSelection,
                            selectionBg = selectionBgColor,
                            onSelectText = { sel ->
                                controls = false
                                activeHighlight = null
                                epubSelection = sel
                            },
                            onHighlightTap = { hlId ->
                                epubSelection = null
                                controls = false
                                activeHighlight = sectionHighlights.firstOrNull { it.id == hlId }
                            },
                            onLinkClick = ::handleLinkClick,
                        )
                    }
                    if (sectionIndex < doc.epub.sectionCount - 1) {
                        item(key = "next_ch") {
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = palette.rule)
                            Button(
                                onClick = { jumpToTarget(sectionIndex + 1, 0f) },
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
            } else {
                var dragAccum by remember { mutableStateOf(0f) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(isRtl, preferences.pdfTapZones, pages.size, sectionIndex) {
                            detectTapGestures { offset ->
                                if (epubSelection != null || activeHighlight != null) {
                                    epubSelection = null
                                    activeHighlight = null
                                    return@detectTapGestures
                                }
                                if (size.width <= 0) return@detectTapGestures
                                val frac = offset.x / size.width
                                when {
                                    preferences.pdfTapZones && frac < 0.28f -> stepPage(if (isRtl) 1 else -1)
                                    preferences.pdfTapZones && frac > 0.72f -> stepPage(if (isRtl) -1 else 1)
                                    else -> controls = !controls
                                }
                            }
                        }
                        .pointerInput(isRtl, pages.size, sectionIndex) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragAccum = 0f },
                                onHorizontalDrag = { _, delta -> dragAccum += delta },
                                onDragEnd = {
                                    val threshold = with(density) { 48.dp.toPx() }
                                    if (dragAccum < -threshold) stepPage(if (isRtl) -1 else 1)
                                    else if (dragAccum > threshold) stepPage(if (isRtl) 1 else -1)
                                    dragAccum = 0f
                                },
                                onDragCancel = { dragAccum = 0f },
                            )
                        },
                ) {
                    if (paired) {
                        val firstPage = pages.getOrNull(pageInSection)
                        val secondPage = pages.getOrNull(pageInSection + 1)
                        val leftPage = if (isRtl) secondPage else firstPage
                        val rightPage = if (isRtl) firstPage else secondPage
                        val leftIdx = if (isRtl) pageInSection + 1 else pageInSection
                        val rightIdx = if (isRtl) pageInSection else pageInSection + 1
                        Row(Modifier.fillMaxSize()) {
                            AndroidEpubPageColumn(
                                page = leftPage,
                                columnKey = "L_${sectionIndex}_$leftIdx",
                                sectionIndex = sectionIndex,
                                headerText = doc.book.title,
                                footerText = if (leftPage != null) "${leftIdx + 1} / ${pages.size}" else "",
                                horizontalPadding = marginHorizontalDp,
                                book = doc.epub,
                                imageCache = imageCache,
                                typography = typography,
                                palette = palette,
                                searchQuery = searchQuery,
                                savedHighlights = sectionHighlights,
                                darkPage = darkPage,
                                activeSelection = epubSelection,
                                selectionBg = selectionBgColor,
                                onSelectText = { sel -> controls = false; activeHighlight = null; epubSelection = sel },
                                onHighlightTap = { hlId -> epubSelection = null; controls = false; activeHighlight = sectionHighlights.firstOrNull { it.id == hlId } },
                                onLinkClick = ::handleLinkClick,
                                onContentAreaMeasured = { measuredColumnSize = it },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .fillMaxHeight()
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.08f), Color.Transparent),
                                        ),
                                    ),
                            )
                            AndroidEpubPageColumn(
                                page = rightPage,
                                columnKey = "R_${sectionIndex}_$rightIdx",
                                sectionIndex = sectionIndex,
                                headerText = chapterTitle,
                                footerText = if (preferences.readerMiniHud) "" else if (rightPage != null) "${rightIdx + 1} / ${pages.size} · $overallPercent%" else "$overallPercent%",
                                horizontalPadding = marginHorizontalDp,
                                book = doc.epub,
                                imageCache = imageCache,
                                typography = typography,
                                palette = palette,
                                searchQuery = searchQuery,
                                savedHighlights = sectionHighlights,
                                darkPage = darkPage,
                                activeSelection = epubSelection,
                                selectionBg = selectionBgColor,
                                onSelectText = { sel -> controls = false; activeHighlight = null; epubSelection = sel },
                                onHighlightTap = { hlId -> epubSelection = null; controls = false; activeHighlight = sectionHighlights.firstOrNull { it.id == hlId } },
                                onLinkClick = ::handleLinkClick,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    } else {
                        AndroidEpubPageColumn(
                            page = pages.getOrNull(pageInSection),
                            columnKey = "S_${sectionIndex}_$pageInSection",
                            sectionIndex = sectionIndex,
                            headerText = chapterTitle,
                            footerText = if (preferences.readerMiniHud) "" else "${pageInSection + 1} / ${pages.size.coerceAtLeast(1)} · $overallPercent%",
                            horizontalPadding = marginHorizontalDp,
                            book = doc.epub,
                            imageCache = imageCache,
                            typography = typography,
                            palette = palette,
                            searchQuery = searchQuery,
                            savedHighlights = sectionHighlights,
                            darkPage = darkPage,
                            activeSelection = epubSelection,
                            selectionBg = selectionBgColor,
                            onSelectText = { sel -> controls = false; activeHighlight = null; epubSelection = sel },
                            onHighlightTap = { hlId -> epubSelection = null; controls = false; activeHighlight = sectionHighlights.firstOrNull { it.id == hlId } },
                            onLinkClick = ::handleLinkClick,
                            onContentAreaMeasured = { measuredColumnSize = it },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            // Persistent freehand drawings overlay (renders saved strokes; captures input only in draw mode)
            if (sec != null) {
                EpubDrawingOverlay(
                    drawings = drawings,
                    sectionIndex = sectionIndex,
                    sectionFraction = currentSectionFraction,
                    pageFractionTolerance = pageFractionTolerance,
                    darkPage = darkPage,
                    drawingMode = drawingMode,
                    eraserActive = drawingEraser,
                    penColorArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                    penStrokeWidth = preferences.pdfDrawingStrokeWidth,
                    onStrokeFinished = { pts ->
                        vm.addDrawing(
                            page = sectionIndex,
                            points = pts,
                            colorArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                            strokeWidth = preferences.pdfDrawingStrokeWidth,
                            anchorFraction = currentSectionFraction,
                        )
                    },
                    onEraseStroke = { id ->
                        nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        vm.removeDrawing(id)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Brightness dimming overlay (placed BEFORE HUD/chrome so it dims only the page, matching PDF)
        val effectiveDimming = dimmingPreview ?: preferences.pdfDimming
        if (effectiveDimming > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = effectiveDimming.coerceIn(0f, 0.75f))))
        }

        // Unified always-on Mini-HUD (shared composable with PDF reader)
        if (preferences.readerMiniHud) {
            val miniLabel = if (effectiveMode == ReadingMode.CONTINUOUS) {
                "$overallPercent% · ${sectionIndex + 1}/${doc.epub.sectionCount}"
            } else {
                "$overallPercent% · ${pageInSection + 1}/${pages.size.coerceAtLeast(1)}"
            }
            val lightPage = palette.pageBackground.luminance() > 0.5f
            ReaderMiniHud(
                progressText = miniLabel,
                visible = !controls && !showSearch,
                contentColor = if (lightPage) Color(0xBB262B29) else Color(0xD6EAECE6),
                shadowColor = if (lightPage) Color(0x80FFFFFF) else Color(0xB3000000),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        // Unified Top controls bar (exact layout, colors, and icon order of Android PDF reader)
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(130)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(color = Ink.Background.copy(alpha = .95f)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 8.dp, end = 8.dp)
                        .heightIn(min = 60.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ activity.finish() }) {
                        Icon(Symbols.Back, t("Back to library", "Volver a la biblioteca"), tint = Ink.Text)
                    }
                    Text(
                        doc.book.title,
                        Modifier.weight(1f).padding(start = 8.dp),
                        color = Ink.Text,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val activeDrawColor = drawingColorPreview ?: preferences.pdfDrawingColor
                    IconButton(
                        onClick = {
                            nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            epubSelection = null
                            activeHighlight = null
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
                    val bmDesc = t("Bookmark chapter", "Marcar capítulo")
                    val bmState = if (isCurrentBookmarked) t("Bookmarked", "Marcado") else t("Not bookmarked", "Sin marcar")
                    IconButton(
                        onClick = {
                            nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            vm.toggleBookmark(listOf(sectionIndex))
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
                    IconButton({ showSearch = true; controls = false }) {
                        Icon(Symbols.Search, t("Search in document", "Buscar en el documento"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                    }
                }
            }
        }

        // Minimal floating drawing bar shown only while Drawing Mode is active
        AnimatedVisibility(
            visible = drawingMode,
            enter = fadeIn(tween(130)),
            exit = fadeOut(tween(110)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .statusBarsPadding()
                .padding(top = 10.dp),
        ) {
            ReaderDrawingBar(
                colorArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                strokeWidth = preferences.pdfDrawingStrokeWidth,
                eraserActive = drawingEraser,
                canUndo = drawings.any { it.page == sectionIndex } || drawings.isNotEmpty(),
                onSelectPen = { drawingEraser = false },
                onSelectEraser = { drawingEraser = true },
                onSelectColor = { argb ->
                    drawingColorPreview = argb
                    vm.setDrawingColor(argb)
                },
                onSelectStrokeWidth = vm::setDrawingStrokeWidth,
                onUndo = {
                    nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.undoLastDrawing(sectionIndex)
                },
                onDone = {
                    drawingMode = false
                    drawingEraser = false
                },
            )
        }

        // EPUB text selection action bar (Highlight, Comment, Translate, Copy, Close | AI)
        epubSelection?.let { sel ->
            val activeHlColor = highlightColorPreview ?: preferences.pdfHighlightColor
            EpubSelectionActionBar(
                selectedText = sel.text,
                highlightColorArgb = activeHlColor,
                compact = true,
                onHighlight = {
                    nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.addEpubHighlight(sectionIndex, sel.text, activeHlColor)
                    epubSelection = null
                },
                onHighlightWithComment = {
                    nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val created = vm.addEpubHighlight(sectionIndex, sel.text, activeHlColor)
                    epubSelection = null
                    if (created != null) editingCommentHighlight = created
                },
                onTranslate = {
                    val cleaned = sel.text.trim()
                    epubSelection = null
                    if (cleaned.isNotEmpty()) translateText = cleaned
                },
                onCopy = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(tr("Selected EPUB text", "Texto del EPUB seleccionado"), sel.text))
                    epubSelection = null
                    coroutineScope.launch { snackbar.showSnackbar(tr("Copied to clipboard", "Copiado al portapapeles")) }
                },
                onAskAi = {
                    vm.aiController.seedFromSelection(sel.text, pageOneBased = sectionIndex + 1)
                    epubSelection = null
                    showAiChat = true
                },
                onDismiss = { epubSelection = null },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }

        // Saved EPUB highlight edit bar (recolor, comment, copy, delete)
        activeHighlight?.let { hl ->
            EpubHighlightActionBar(
                highlight = hl,
                activePaletteColor = highlightColorPreview ?: preferences.pdfHighlightColor,
                onRecolor = { newColor ->
                    nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.updateHighlightColor(hl.id, newColor)
                },
                onEditComment = {
                    activeHighlight = null
                    editingCommentHighlight = hl
                },
                onCopy = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(tr("Highlighted text", "Texto resaltado"), hl.text))
                    activeHighlight = null
                    coroutineScope.launch { snackbar.showSnackbar(tr("Copied to clipboard", "Copiado al portapapeles")) }
                },
                onDelete = {
                    nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    vm.removeHighlight(hl.id)
                    activeHighlight = null
                },
                onDismiss = { activeHighlight = null },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }

        // Unified Floating jump-back pill (exact alignment & style of Android PDF reader)
        AnimatedVisibility(
            visible = returnPosition != null && !controls && !showSearch,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(100)),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
        ) {
            val prev = returnPosition
            if (prev != null) {
                Surface(
                    color = Ink.Surface.copy(alpha = .96f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    shadowElevation = 4.dp,
                ) {
                    Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            returnPosition = null
                            jumpToTarget(prev.first, fraction = prev.second, recordReturn = false)
                        }) {
                            Icon(Symbols.Back, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(t("Back to ch. ${prev.first + 1}", "Volver al cap. ${prev.first + 1}"), color = Ink.Text, style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton({ returnPosition = null }) {
                            Icon(Symbols.Close, t("Dismiss return", "Descartar volver"), Modifier.size(16.dp), tint = Ink.Muted)
                        }
                    }
                }
            }
        }

        // Unified Bottom translucent HUD (rounded top corners, inline mode dropdown, settings gear, slim 3dp scrubber + preview bubble)
        AnimatedVisibility(
            visible = controls && !showSearch,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(130)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val displayFrac = scrubProgress ?: overallProgress
            val displayPct = (displayFrac * 100f).roundToInt().coerceIn(0, 100)
            val previewChapter = remember(scrubProgress, doc.epub) {
                val frac = scrubProgress ?: return@remember null
                val (secIdx, _) = doc.epub.positionForOverallProgress(frac)
                doc.epub.chapterTitleFor(secIdx)
            }
            val progressLabel = remember(effectiveMode, sectionIndex, doc.epub.sectionCount, pageInSection, pages.size, paired, overallPercent) {
                if (effectiveMode == ReadingMode.CONTINUOUS) {
                    "${tr("Ch.", "Cap.")} ${sectionIndex + 1}/${doc.epub.sectionCount} · $overallPercent%"
                } else {
                    val pageSpan = if (paired && pageInSection + 1 < pages.size) {
                        "${pageInSection + 1}–${pageInSection + 2}/${pages.size}"
                    } else {
                        "${pageInSection + 1}/${pages.size.coerceAtLeast(1)}"
                    }
                    "$pageSpan · $overallPercent%"
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (scrubProgress != null) {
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
                                "$displayPct%",
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            if (!previewChapter.isNullOrBlank()) {
                                Text(
                                    previewChapter,
                                    color = Ink.Text,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Surface(
                    color = Ink.Background.copy(alpha = .95f),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 18.dp)
                            .padding(top = 12.dp, bottom = 14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ showJump = true }) {
                                Text(progressLabel, color = Ink.Text, style = MaterialTheme.typography.labelLarge)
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
                                    epubModes.forEach { choice ->
                                        val isSelected = choice == effectiveMode
                                        val autoTag = autoDoublePage && choice == ReadingMode.DOUBLE_PAGE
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
                                                nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                if (autoDoublePage && choice != ReadingMode.DOUBLE_PAGE) {
                                                    vm.setDoublePageLandscape(false)
                                                }
                                                vm.changeMode(choice, ReadingAnchor(sectionIndex, currentSectionFraction))
                                            },
                                        )
                                    }
                                }
                            }
                            IconButton({ showSettings = true }) {
                                Icon(Symbols.Settings, t("Reader settings", "Ajustes del lector"), tint = Ink.Text, modifier = Modifier.size(20.dp))
                            }
                        }
                        val sliderDirection = if (isRtl) LayoutDirection.Rtl else LocalLayoutDirection.current
                        val progressDesc = t("Reading progress", "Progreso de lectura")
                        CompositionLocalProvider(LocalLayoutDirection provides sliderDirection) {
                            Slider(
                                value = displayFrac.coerceIn(0f, 1f),
                                onValueChange = { scrubProgress = it.coerceIn(0f, 1f) },
                                onValueChangeFinished = {
                                    val target = scrubProgress
                                    scrubProgress = null
                                    if (target != null) {
                                        val (secIdx, secFrac) = doc.epub.positionForOverallProgress(target)
                                        jumpToTarget(secIdx, fraction = secFrac)
                                    }
                                },
                                valueRange = 0f..1f,
                                thumb = { Box(Modifier.size(12.dp).background(Ink.Accent, CircleShape)) },
                                track = {
                                    Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line, CircleShape), contentAlignment = Alignment.CenterStart) {
                                        Box(Modifier.fillMaxWidth(displayFrac.coerceIn(0f, 1f)).fillMaxHeight().background(Ink.Accent, CircleShape))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = progressDesc },
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (returnPosition != null && !controls) 70.dp else 16.dp))
    }

    // Unified Contents, Bookmarks & Highlights Sheet (matching PdfContentsSheet)
    if (showContents) {
        ReaderSheet(dismiss = { showContents = false }, fixedHeight = true) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                EditorialEqualTabBar(
                    tabs = listOf(
                        EditorialTab("0", t("Contents", "Índice")),
                        EditorialTab("1", t("Bookmarks", "Marcadores"), count = bookmarks.size.takeIf { it > 0 }),
                        EditorialTab("2", t("Highlights", "Resaltados"), count = highlights.size.takeIf { it > 0 }),
                    ),
                    selectedKey = contentsTab.toString(),
                    onSelect = { contentsTab = it.toIntOrNull() ?: 0 },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                if (contentsTab == 0) {
                    val entries = doc.epub.toc
                    if (entries.isEmpty()) {
                        LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                            itemsIndexed(doc.epub.spine) { idx, _ ->
                                val active = idx == sectionIndex
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(idx, recordReturn = true)
                                        }
                                        .padding(vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        t("Chapter ${idx + 1}", "Capítulo ${idx + 1}"),
                                        Modifier.weight(1f),
                                        color = if (active) Ink.Accent else Ink.Text,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text("${idx + 1}", color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    } else {
                        val activeToc = entries.indexOfFirst { it.section == sectionIndex && it.depth == 0 }
                            .takeIf { it >= 0 }
                            ?: entries.indexOfFirst { it.section == sectionIndex }
                                .takeIf { it >= 0 }
                            ?: entries.indexOfLast { it.section < sectionIndex }
                        val tocListState = rememberLazyListState(
                            initialFirstVisibleItemIndex = (activeToc - 2).coerceIn(0, entries.lastIndex.coerceAtLeast(0)),
                        )
                        LazyColumn(state = tocListState, modifier = Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                            itemsIndexed(entries) { idx, entry ->
                                val active = idx == activeToc
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(entry.section, anchor = entry.fragment, recordReturn = true)
                                        }
                                        .padding(start = (entry.depth.coerceIn(0, 4) * 16).dp, top = 14.dp, bottom = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        entry.label.ifBlank { t("Chapter ${entry.section + 1}", "Capítulo ${entry.section + 1}") },
                                        Modifier.weight(1f).padding(end = 12.dp),
                                        color = if (active) Ink.Accent else Ink.Text,
                                        style = if (entry.depth == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (bookmarks.any { it.page == entry.section }) {
                                        Icon(Symbols.Bookmark, null, Modifier.size(15.dp).padding(end = 4.dp), tint = Ink.Warm)
                                    }
                                    Text(
                                        "${entry.section + 1}",
                                        color = if (active) Ink.Accent else Ink.Muted,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                } else if (contentsTab == 2) {
                    if (highlights.isEmpty()) {
                        Text(
                            t(
                                "No highlights yet. Long-press text and tap Highlight to save passages locally.",
                                "Todavía no hay resaltados. Mantén pulsado el texto y pulsa Resaltar para guardar pasajes localmente.",
                            ),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                            items(highlights, key = { "ehl:${it.id}" }) { hl ->
                                val current = hl.page == sectionIndex
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(hl.page, recordReturn = true)
                                        }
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
                                            Text(
                                                hl.comment,
                                                color = Ink.Text.copy(alpha = 0.85f),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            t("Chapter ${hl.page + 1}", "Capítulo ${hl.page + 1}"),
                                            color = Ink.Muted,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                    IconButton(onClick = { showContents = false; editingCommentHighlight = hl }) {
                                        Icon(
                                            Symbols.Comment,
                                            if (hl.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                                            Modifier.size(16.dp),
                                            tint = if (hl.comment.isNotBlank()) Ink.Accent else Ink.Muted,
                                        )
                                    }
                                    IconButton(onClick = { vm.removeHighlight(hl.id) }) {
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
                                "No bookmarks yet. Tap the bookmark icon in the top bar to save a chapter.",
                                "Todavía no hay marcadores. Pulsa el icono de marcador en la barra superior para guardar un capítulo.",
                            ),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                            itemsIndexed(bookmarks) { _, bm ->
                                val current = bm.page == sectionIndex
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(bm.page, recordReturn = true)
                                        }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Symbols.Bookmark, null, Modifier.size(18.dp), tint = Ink.Warm)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            t("Chapter ${bm.page + 1}", "Capítulo ${bm.page + 1}"),
                                            color = if (current) Ink.Accent else Ink.Text,
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        if (bm.label.isNotBlank()) {
                                            Text(
                                                bm.label,
                                                color = Ink.Muted,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    IconButton(onClick = { vm.removeBookmark(bm.page) }) {
                                        Icon(Symbols.Close, t("Remove", "Eliminar"), Modifier.size(17.dp), tint = Ink.Muted)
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

    // Search Sheet
    if (showSearch) {
        ReaderSheet(dismiss = { showSearch = false }, fixedHeight = true) {
            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t("Search in document", "Buscar en el documento"), style = MaterialTheme.typography.headlineMedium)
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { next ->
                        searchQuery = next
                        searchJob?.cancel()
                        if (next.trim().length < 2) {
                            searchResults = emptyList()
                            searching = false
                        } else {
                            searchJob = coroutineScope.launch {
                                delay(220L)
                                searching = true
                                searchResults = withContext(Dispatchers.IO) { doc.epub.search(next) }
                                searching = false
                            }
                        }
                    },
                    placeholder = { Text(t("Search in book…", "Buscar en el libro…")) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (searching) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink.Accent)
                } else if (searchQuery.trim().length >= 2) {
                    Text(t("${searchResults.size} matches", "${searchResults.size} coincidencias"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(searchResults) { _, hit ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Ink.Raised)
                                .clickable {
                                    showSearch = false
                                    jumpToTarget(hit.section, blockIdx = hit.blockIndex, recordReturn = true)
                                }
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(hit.chapterTitle, style = MaterialTheme.typography.labelSmall, color = Ink.Accent)
                            Text(hit.snippet, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }

    // Revamped Editorial Tabbed Reader Settings Sheet (Text | Display | Tools — zero scroll fatigue)
    if (showSettings) {
        val effectiveDim = (dimmingPreview ?: preferences.pdfDimming).coerceIn(0f, 0.75f)
        var settingsTab by rememberSaveable { mutableStateOf("text") }
        ReaderSheet(
            dismiss = {
                dimmingPreview?.let(vm::setDimming)
                dimmingPreview = null
                highlightColorPreview = null
                drawingColorPreview = null
                showSettings = false
            },
        ) {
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
                    "${typography.clampedFontSizeSp.roundToInt()} pt · ${preferences.pageTheme.localizedLabel()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            EditorialEqualTabBar(
                tabs = listOf(
                    EditorialTab("text", t("Text", "Texto")),
                    EditorialTab("display", t("Display", "Vista")),
                    EditorialTab("tools", t("Tools", "Herram.")),
                ),
                selectedKey = settingsTab,
                onSelect = { settingsTab = it },
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(top = 18.dp, bottom = 24.dp),
            ) {
                when (settingsTab) {
                    "text" -> {
                        // Font size first — most common live reading tweak
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(t("Font size", "Tamaño de fuente"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                            Text("${typography.clampedFontSizeSp.roundToInt()} pt", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { vm.setEpubFontSize(typography.clampedFontSizeSp - 1f) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) { Text("A−", color = Ink.Text, style = MaterialTheme.typography.titleMedium) }
                            Slider(
                                value = typography.clampedFontSizeSp,
                                onValueChange = { vm.setEpubFontSize(it) },
                                valueRange = 13f..32f,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { vm.setEpubFontSize(typography.clampedFontSizeSp + 1f) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) { Text("A+", color = Ink.Text, style = MaterialTheme.typography.titleMedium) }
                        }

                        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                        AndroidSettingsEyebrow(t("Typography", "Tipografía"))
                        Spacer(Modifier.height(8.dp))
                        val fontShape = RoundedCornerShape(8.dp)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(fontShape)
                                .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), fontShape)
                                .height(IntrinsicSize.Min),
                        ) {
                            EpubFontFamily.entries.forEachIndexed { idx, fam ->
                                val active = typography.customFontKey == null && typography.fontFamily == fam
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .heightIn(min = 42.dp)
                                        .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                        .clickable { vm.setEpubFontFamily(fam.name) }
                                        .semantics { this.selected = active }
                                        .padding(horizontal = 6.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        fam.label,
                                        fontFamily = fam.composeFamily,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) Ink.Accent else Ink.Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (idx < EpubFontFamily.entries.lastIndex) {
                                    VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(t("Custom fonts (.ttf)", "Fuentes personalizadas (.ttf)"), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                            TextButton(
                                onClick = { pickFontLauncher.launch(arrayOf("*/*")) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(Symbols.Add, null, Modifier.size(15.dp), tint = Ink.Accent)
                                Spacer(Modifier.width(4.dp))
                                Text(t("Add .ttf", "Añadir .ttf"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        if (customFonts.isNotEmpty()) {
                            customFonts.forEachIndexed { idx, entry ->
                                val active = typography.customFontKey == entry.fileName
                                val previewFamily = remember(entry.file) { AndroidCustomFontLoader.load(entry.file) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (active) Ink.Accent.copy(alpha = 0.10f) else Color.Transparent)
                                        .clickable { vm.setEpubFontFamily(EpubCustomFonts.storedKey(entry.fileName)) }
                                        .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.width(2.dp).height(18.dp).background(if (active) Ink.Accent else Color.Transparent))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = entry.displayName,
                                        fontFamily = previewFamily ?: typography.fontFamily.composeFamily,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (active) Ink.Accent else Ink.Text,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (active) Icon(Symbols.Check, null, Modifier.size(17.dp), tint = Ink.Accent)
                                    IconButton(
                                        onClick = {
                                            val wasActive = typography.customFontKey == entry.fileName
                                            EpubCustomFonts.deleteFont(entry.fileName, fontsDir)
                                            customFonts = EpubCustomFonts.listCustomFonts(fontsDir)
                                            if (wasActive) vm.setEpubFontFamily(EpubFontFamily.SERIF.name)
                                        },
                                    ) {
                                        Icon(Symbols.Delete, t("Remove font", "Eliminar fuente"), Modifier.size(17.dp), tint = Ink.Muted)
                                    }
                                }
                                if (idx < customFonts.lastIndex) {
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                                }
                            }
                        }

                        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(t("Line spacing", "Interlineado"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                            Text(String.format("%.2f×", typography.clampedLineHeight), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                        }
                        Slider(
                            value = typography.clampedLineHeight,
                            onValueChange = { vm.setEpubLineHeight(it) },
                            valueRange = 1.2f..2.1f,
                        )

                        Spacer(Modifier.height(10.dp))
                        AndroidSettingsEyebrow(t("Margins", "Márgenes"))
                        Spacer(Modifier.height(8.dp))
                        SegmentedRowPicker(
                            options = listOf(0, 1, 2),
                            selected = typography.clampedMarginLevel,
                            labelOf = { lvl ->
                                when (lvl) {
                                    0 -> t("Compact", "Compactos")
                                    1 -> t("Balanced", "Equilibrados")
                                    else -> t("Wide", "Amplios")
                                }
                            },
                            onSelect = vm::setEpubMargins,
                        )

                        Spacer(Modifier.height(8.dp))
                        ReaderSettingsSwitchRow(
                            t("Justify text", "Justificar texto"),
                            t("Align paragraph text cleanly along both margins", "Alinea los párrafos en ambos márgenes"),
                            typography.justify,
                            vm::setEpubJustify,
                        )
                    }

                    "display" -> {
                        AndroidSettingsEyebrow(t("Reading mode", "Modo de lectura"))
                        Spacer(Modifier.height(8.dp))
                        ModePicker(effectiveMode, onSelect = { choice ->
                            nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            if (autoDoublePage && choice != ReadingMode.DOUBLE_PAGE) {
                                vm.setDoublePageLandscape(false)
                            }
                            vm.changeMode(choice, ReadingAnchor(sectionIndex, currentSectionFraction))
                        }, modes = epubModes)

                        Spacer(Modifier.height(18.dp))
                        AndroidSettingsEyebrow(t("Page appearance", "Aspecto de página"))
                        Spacer(Modifier.height(8.dp))
                        PageThemePicker(preferences.pageTheme) { choice ->
                            nativeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            vm.changePageTheme(choice)
                        }

                        Spacer(Modifier.height(18.dp))
                        AndroidDimmingControlRow(
                            dimming = effectiveDim,
                            onDimmingChange = { dimmingPreview = it },
                            onDimmingFinished = {
                                val finalVal = dimmingPreview
                                dimmingPreview = null
                                if (finalVal != null) vm.setDimming(finalVal)
                            },
                        )

                        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                        ReaderSettingsSwitchRow(
                            t("Double-page in landscape", "Doble página en horizontal"),
                            t("Auto-pair pages side-by-side on wide screens", "Empareja páginas automáticamente en pantallas anchas"),
                            preferences.pdfDoublePageLandscape,
                            vm::setDoublePageLandscape,
                        )
                        if (effectiveMode == ReadingMode.DOUBLE_PAGE || preferences.pdfDoublePageLandscape) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                            ReaderSettingsSwitchRow(
                                t("Right-to-left spreads", "Doble página de derecha a izquierda"),
                                t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"),
                                preferences.pdfDoublePageRtl,
                                vm::setDoublePageRtl,
                            )
                        }
                    }

                    else -> {
                        AndroidSettingsEyebrow(t("Annotations", "Anotaciones"))
                        Spacer(Modifier.height(12.dp))
                        HighlighterColorPicker(
                            selectedArgb = highlightColorPreview ?: preferences.pdfHighlightColor,
                            onColorSelected = { argb ->
                                highlightColorPreview = argb
                                vm.setHighlightColor(argb)
                            },
                            title = t("Highlighter", "Resaltador"),
                        )

                        Spacer(Modifier.height(16.dp))
                        DrawingColorPicker(
                            selectedArgb = drawingColorPreview ?: preferences.pdfDrawingColor,
                            onColorSelected = { argb ->
                                drawingColorPreview = argb
                                vm.setDrawingColor(argb)
                            },
                            title = t("Drawing pen", "Lápiz de dibujo"),
                        )

                        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)

                        AndroidSettingsEyebrow(t("Controls", "Controles"))
                        Spacer(Modifier.height(4.dp))
                        ReaderSettingsSwitchRow(
                            t("Tap zones", "Zonas táctiles"),
                            t("Tap left/right edges to turn pages", "Pulsa los bordes izquierdo o derecho para pasar página"),
                            preferences.pdfTapZones,
                            vm::setTapZones,
                        )
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                        ReaderSettingsSwitchRow(
                            t("Keep screen awake", "Mantener pantalla encendida"),
                            t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"),
                            preferences.keepAwake,
                            vm::setKeepAwake,
                        )
                    }
                }
            }
        }
    }

    // Jump to chapter dialog (matching PDF's Go to page dialog)
    if (showJump && doc.epub.sectionCount > 0) {
        var chapterInput by remember { mutableStateOf((sectionIndex + 1).toString()) }
        val valid = chapterInput.toIntOrNull()?.let { it in 1..doc.epub.sectionCount } == true
        val jump = {
            chapterInput.toIntOrNull()?.takeIf { it in 1..doc.epub.sectionCount }?.let { oneBased ->
                jumpToTarget(oneBased - 1, recordReturn = true)
                showJump = false
            }
        }
        AlertDialog(
            onDismissRequest = { showJump = false },
            title = { Text(t("Go to chapter", "Ir al capítulo")) },
            text = {
                OutlinedTextField(
                    value = chapterInput,
                    onValueChange = { chapterInput = it.filter(Char::isDigit).take(6) },
                    label = { Text(t("Chapter 1–${doc.epub.sectionCount}", "Capítulo 1–${doc.epub.sectionCount}")) },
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

    // Footnote Popover
    activeFootnote?.let { note ->
        AlertDialog(
            onDismissRequest = { activeFootnote = null },
            containerColor = Ink.Surface,
            title = { Text(t("Footnote ${note.label}", "Nota ${note.label}"), color = Ink.Text) },
            text = {
                Text(
                    note.text,
                    color = Ink.Text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { activeFootnote = null }) { Text(t("Close", "Cerrar")) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val target = note.target
                        activeFootnote = null
                        jumpToTarget(target.section, anchor = target.fragment, recordReturn = true)
                    },
                ) { Text(t("Go to note", "Ir a la nota")) }
            },
        )
    }

    if (showAiChat) {
        ReaderSheet(dismiss = { showAiChat = false }, fixedHeight = true) {
            ReaderAiConversationPanel(
                state = aiState,
                config = openRouterConfig,
                bookTitle = doc.book.title,
                currentPageZeroBased = sectionIndex,
                totalPages = doc.epub.sectionCount,
                isEpub = true,
                onDraftChange = vm.aiController::updateDraft,
                onSend = { vm.aiController.send(openRouterConfig, currentPageOneBased = sectionIndex + 1) },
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

    editingCommentHighlight?.let { hl ->
        var draft by remember(hl.id) { mutableStateOf(hl.comment) }
        AlertDialog(
            onDismissRequest = { editingCommentHighlight = null },
            containerColor = Ink.Surface,
            title = { Text(if (hl.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"), color = Ink.Text) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 2000) draft = it },
                    placeholder = { Text(t("Write a comment or note…", "Escribe un comentario o nota…"), color = Ink.Muted) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.updateHighlightComment(hl.id, draft); editingCommentHighlight = null }) {
                    Text(t("Save", "Guardar"), color = Ink.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingCommentHighlight = null }) { Text(t("Cancel", "Cancelar"), color = Ink.Muted) }
            },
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
                isEpub = true,
                currentVisiblePageOrSection = sectionIndex,
                totalPagesOrSections = doc.epub.sectionCount,
                onStartDownload = vm.readAloudController::startDownload,
                onCancelDownload = vm.readAloudController::cancelDownload,
                onDeleteModel = vm.readAloudController::deleteModel,
                onTogglePlayPause = { vm.readAloudController.togglePlayPause(sectionIndex) },
                onStop = vm.readAloudController::stop,
                onSkipPrevious = { vm.readAloudController.skipPrevious(sectionIndex) },
                onSkipNext = { vm.readAloudController.skipNext(sectionIndex) },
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
}

@Composable
private fun AndroidEpubPageColumn(
    page: EpubPage?,
    columnKey: String,
    sectionIndex: Int,
    headerText: String,
    footerText: String,
    horizontalPadding: Dp,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    savedHighlights: List<PdfHighlightEntity>,
    darkPage: Boolean,
    activeSelection: EpubTextSelection?,
    selectionBg: Color,
    onSelectText: (EpubTextSelection) -> Unit,
    onHighlightTap: (String) -> Unit,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
    onContentAreaMeasured: ((IntSize) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = horizontalPadding, vertical = 14.dp)) {
        Text(
            text = headerText,
            style = MaterialTheme.typography.labelSmall,
            color = palette.mutedText.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { if (it.width > 0 && it.height > 0) onContentAreaMeasured?.invoke(it) },
        ) {
            if (page != null) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy((typography.clampedFontSizeSp * 0.56f).dp),
                ) {
                    page.slices.forEachIndexed { sIdx, slice ->
                        AndroidEpubSliceView(
                            slice = slice,
                            textKey = "${columnKey}_$sIdx",
                            sectionIndex = sectionIndex,
                            book = book,
                            imageCache = imageCache,
                            typography = typography,
                            palette = palette,
                            searchQuery = searchQuery,
                            savedHighlights = savedHighlights,
                            darkPage = darkPage,
                            activeSelection = activeSelection,
                            selectionBg = selectionBg,
                            onSelectText = onSelectText,
                            onHighlightTap = onHighlightTap,
                            onLinkClick = onLinkClick,
                        )
                    }
                }
            }
        }
        Text(
            text = footerText,
            style = MaterialTheme.typography.labelSmall,
            color = palette.mutedText.copy(alpha = 0.78f),
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun AndroidEpubSliceView(
    slice: EpubPageSlice,
    textKey: String,
    sectionIndex: Int,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    savedHighlights: List<PdfHighlightEntity>,
    darkPage: Boolean,
    activeSelection: EpubTextSelection?,
    selectionBg: Color,
    onSelectText: (EpubTextSelection) -> Unit,
    onHighlightTap: (String) -> Unit,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    val activeRange = activeSelection?.takeIf { it.textKey == textKey }?.let { it.start..it.end }
    when (slice) {
        is EpubPageSlice.Heading -> {
            AndroidEpubInteractiveText(
                text = EpubPaginator.applyLinkAndSearchStyling(
                    slice.text, palette.link, searchQuery, palette.highlight,
                    savedHighlights = savedHighlights, darkPage = darkPage,
                    selectionRange = activeRange, selectionBg = selectionBg,
                ),
                textKey = textKey,
                sectionIndex = sectionIndex,
                style = EpubPaginator.textStyleForHeading(slice.level, typography, palette.text),
                onSelectText = onSelectText,
                onHighlightTap = onHighlightTap,
                onLinkClick = onLinkClick,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            )
        }
        is EpubPageSlice.Paragraph -> {
            AndroidEpubInteractiveText(
                text = EpubPaginator.applyLinkAndSearchStyling(
                    slice.text, palette.link, searchQuery, palette.highlight,
                    savedHighlights = savedHighlights, darkPage = darkPage,
                    selectionRange = activeRange, selectionBg = selectionBg,
                ),
                textKey = textKey,
                sectionIndex = sectionIndex,
                style = EpubPaginator.textStyleForBody(typography, palette.text, slice.align, indentFirstLine = slice.indent),
                onSelectText = onSelectText,
                onHighlightTap = onHighlightTap,
                onLinkClick = onLinkClick,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is EpubPageSlice.Blockquote -> {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(palette.quoteBar))
                Spacer(Modifier.width(12.dp))
                AndroidEpubInteractiveText(
                    text = EpubPaginator.applyLinkAndSearchStyling(
                        slice.text, palette.link, searchQuery, palette.highlight,
                        savedHighlights = savedHighlights, darkPage = darkPage,
                        selectionRange = activeRange, selectionBg = selectionBg,
                    ),
                    textKey = textKey,
                    sectionIndex = sectionIndex,
                    style = EpubPaginator.textStyleForBody(typography, palette.mutedText, EpubTextAlign.START, indentFirstLine = false, italic = true),
                    onSelectText = onSelectText,
                    onHighlightTap = onHighlightTap,
                    onLinkClick = onLinkClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        is EpubPageSlice.ListItem -> {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = (slice.depth * 16).dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (slice.isContinuation) "" else slice.marker,
                    style = EpubPaginator.textStyleForBody(typography, palette.mutedText, EpubTextAlign.START),
                    modifier = Modifier.widthIn(min = 16.dp),
                )
                AndroidEpubInteractiveText(
                    text = EpubPaginator.applyLinkAndSearchStyling(
                        slice.text, palette.link, searchQuery, palette.highlight,
                        savedHighlights = savedHighlights, darkPage = darkPage,
                        selectionRange = activeRange, selectionBg = selectionBg,
                    ),
                    textKey = textKey,
                    sectionIndex = sectionIndex,
                    style = EpubPaginator.textStyleForBody(typography, palette.text, EpubTextAlign.START),
                    onSelectText = onSelectText,
                    onHighlightTap = onHighlightTap,
                    onLinkClick = onLinkClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        is EpubPageSlice.CodeBlock -> {
            Surface(color = palette.codeBackground, shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                Text(slice.text, style = EpubPaginator.textStyleForCode(typography, palette.text), modifier = Modifier.padding(10.dp))
            }
        }
        is EpubPageSlice.Image -> {
            val maxHDp = with(LocalDensity.current) { slice.maxHeightPx.toDp() }
            AndroidEpubImageBlock(book, imageCache, slice.resourcePath, slice.alt, slice.caption, maxHDp, palette)
        }
        is EpubPageSlice.Table -> {
            AndroidEpubTableBlock(slice.rows, slice.hasHeader, typography, palette)
        }
        is EpubPageSlice.HorizontalRule -> {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = palette.rule)
        }
    }
}

@Composable
private fun AndroidEpubBlockView(
    block: EpubBlock,
    textKey: String,
    sectionIndex: Int,
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    savedHighlights: List<PdfHighlightEntity>,
    darkPage: Boolean,
    activeSelection: EpubTextSelection?,
    selectionBg: Color,
    onSelectText: (EpubTextSelection) -> Unit,
    onHighlightTap: (String) -> Unit,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    when (block) {
        is EpubBlock.Heading -> AndroidEpubSliceView(EpubPageSlice.Heading(0, block.level, block.text), textKey, sectionIndex, book, imageCache, typography, palette, searchQuery, savedHighlights, darkPage, activeSelection, selectionBg, onSelectText, onHighlightTap, onLinkClick)
        is EpubBlock.Paragraph -> AndroidEpubSliceView(EpubPageSlice.Paragraph(0, block.text, block.indent, block.align, false), textKey, sectionIndex, book, imageCache, typography, palette, searchQuery, savedHighlights, darkPage, activeSelection, selectionBg, onSelectText, onHighlightTap, onLinkClick)
        is EpubBlock.Blockquote -> AndroidEpubSliceView(EpubPageSlice.Blockquote(0, block.text, false), textKey, sectionIndex, book, imageCache, typography, palette, searchQuery, savedHighlights, darkPage, activeSelection, selectionBg, onSelectText, onHighlightTap, onLinkClick)
        is EpubBlock.ListItem -> AndroidEpubSliceView(EpubPageSlice.ListItem(0, block.marker, block.depth, block.text, false), textKey, sectionIndex, book, imageCache, typography, palette, searchQuery, savedHighlights, darkPage, activeSelection, selectionBg, onSelectText, onHighlightTap, onLinkClick)
        is EpubBlock.CodeBlock -> AndroidEpubSliceView(EpubPageSlice.CodeBlock(0, block.text), textKey, sectionIndex, book, imageCache, typography, palette, searchQuery, savedHighlights, darkPage, activeSelection, selectionBg, onSelectText, onHighlightTap, onLinkClick)
        is EpubBlock.Image -> AndroidEpubImageBlock(book, imageCache, block.resourcePath, block.alt, block.caption, 360.dp, palette)
        is EpubBlock.Table -> AndroidEpubTableBlock(block.rows, block.hasHeader, typography, palette)
        is EpubBlock.HorizontalRule -> HorizontalDivider(Modifier.padding(vertical = 10.dp), color = palette.rule)
    }
}

@Composable
private fun AndroidEpubInteractiveText(
    text: AnnotatedString,
    textKey: String,
    sectionIndex: Int,
    style: androidx.compose.ui.text.TextStyle,
    onSelectText: (EpubTextSelection) -> Unit,
    onHighlightTap: (String) -> Unit,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val hasLinksOrHighlights = remember(text) {
        text.getStringAnnotations(EpubBook.TAG_EPUB_HREF, 0, text.length).isNotEmpty() ||
            text.getStringAnnotations(EpubPaginator.TAG_EPUB_HIGHLIGHT, 0, text.length).isNotEmpty()
    }
    var anchorOffset by remember { mutableStateOf(-1) }
    val latestOnSelect by rememberUpdatedState(onSelectText)
    val latestOnHighlightTap by rememberUpdatedState(onHighlightTap)
    val latestOnLinkClick by rememberUpdatedState(onLinkClick)

    Text(
        text = text,
        style = style,
        onTextLayout = { layoutResult = it },
        modifier = modifier
            .pointerInput(textKey, text.text) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { pos ->
                        val layout = layoutResult ?: return@detectDragGesturesAfterLongPress
                        val rawOffset = layout.getOffsetForPosition(pos)
                        val word = EpubSelectionMath.wordBoundsAt(text.text, rawOffset) ?: return@detectDragGesturesAfterLongPress
                        anchorOffset = rawOffset
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        val picked = text.text.substring(word.first, word.last + 1).trim()
                        if (picked.isNotEmpty()) {
                            latestOnSelect(EpubTextSelection(sectionIndex, textKey, word.first, word.last, picked))
                        }
                    },
                    onDrag = { change, _ ->
                        val layout = layoutResult ?: return@detectDragGesturesAfterLongPress
                        if (anchorOffset < 0) return@detectDragGesturesAfterLongPress
                        change.consume()
                        val curOffset = layout.getOffsetForPosition(change.position)
                        val range = EpubSelectionMath.rangeBetween(text.text, anchorOffset, curOffset) ?: return@detectDragGesturesAfterLongPress
                        val picked = text.text.substring(range.first, range.last + 1).trim()
                        if (picked.isNotEmpty()) {
                            latestOnSelect(EpubTextSelection(sectionIndex, textKey, range.first, range.last, picked))
                        }
                    },
                    onDragEnd = { anchorOffset = -1 },
                    onDragCancel = { anchorOffset = -1 },
                )
            }
            .then(
                if (hasLinksOrHighlights) {
                    Modifier.pointerInput(text) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                            if (up.isConsumed) return@awaitEachGesture
                            val layout = layoutResult ?: return@awaitEachGesture
                            val offset = layout.getOffsetForPosition(up.position)
                            val href = text.getStringAnnotations(EpubBook.TAG_EPUB_HREF, offset, offset).firstOrNull()
                            if (href != null) {
                                up.consume()
                                val isNote = text.getStringAnnotations(EpubBook.TAG_EPUB_NOTEREF, offset, offset).isNotEmpty()
                                val label = text.text.substring(href.start, href.end).trim()
                                latestOnLinkClick(href.item, isNote, label)
                                return@awaitEachGesture
                            }
                            val hl = text.getStringAnnotations(EpubPaginator.TAG_EPUB_HIGHLIGHT, offset, offset).firstOrNull()
                            if (hl != null) {
                                up.consume()
                                latestOnHighlightTap(hl.item)
                            }
                        }
                    }
                } else Modifier,
            ),
    )
}

@Composable
private fun AndroidEpubImageBlock(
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
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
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
                modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight).clip(RoundedCornerShape(4.dp)),
            )
        }
        if (!caption.isNullOrBlank()) {
            Text(caption, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = palette.mutedText, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AndroidEpubTableBlock(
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
