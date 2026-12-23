package app.dandelion.reader.reader

import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.epub.*
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.ReaderSheet
import app.dandelion.reader.ui.Symbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foliate-inspired Android EPUB Reader integrated inside [ReaderActivity].
 */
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
    val lifecycle = LocalLifecycleOwner.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 48)
    val coroutineScope = rememberCoroutineScope()

    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val autoDoublePage = isLandscape && preferences.pdfDoublePageLandscape && (mode == ReadingMode.BOOK || mode == ReadingMode.BOOK_RTL)
    val effectiveMode = if (autoDoublePage) ReadingMode.DOUBLE_PAGE else mode
    val paired = effectiveMode == ReadingMode.DOUBLE_PAGE
    val isRtl = mode == ReadingMode.BOOK_RTL ||
        (effectiveMode == ReadingMode.DOUBLE_PAGE && preferences.pdfDoublePageRtl) ||
        (doc.epub.rtl && mode != ReadingMode.BOOK)

    val typography = remember(
        preferences.epubFontFamily,
        preferences.epubFontSizeSp,
        preferences.epubLineHeight,
        preferences.epubMargins,
        preferences.epubJustify,
    ) {
        EpubTypography(
            fontFamily = EpubFontFamily.fromStored(preferences.epubFontFamily),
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
    var contentsTab by rememberSaveable { mutableStateOf(0) } // 0 = TOC, 1 = Bookmarks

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

    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    LaunchedEffect(controls, preferences.pageTheme) {
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val lightBg = preferences.pageTheme == PageTheme.ORIGINAL || preferences.pageTheme == PageTheme.SEPIA
        bars.isAppearanceLightStatusBars = !controls && lightBg
        bars.isAppearanceLightNavigationBars = !controls && lightBg
        if (controls) bars.show(WindowInsetsCompat.Type.systemBars())
        else bars.hide(WindowInsetsCompat.Type.systemBars())
    }

    LaunchedEffect(preferences.keepAwake) {
        if (preferences.keepAwake) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    LaunchedEffect(preferences.volumeKeyNavigation) {
        activity.volumeKeyNavEnabled = preferences.volumeKeyNavigation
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

    BackHandler(enabled = activeFootnote != null || showSearch || showContents || showSettings) {
        when {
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .onSizeChanged { viewportSize = it },
    ) {
        val sec = currentSection
        if (sec == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Ink.Accent)
        } else if (effectiveMode == ReadingMode.CONTINUOUS) {
            SelectionContainer {
                LazyColumn(
                    state = continuousListState,
                    contentPadding = PaddingValues(horizontal = marginHorizontalDp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { controls = !controls }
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
                    itemsIndexed(sec.blocks, key = { idx, _ -> "b_${sec.index}_$idx" }) { _, block ->
                        AndroidEpubBlockView(block, doc.epub, imageCache, typography, palette, searchQuery, ::handleLinkClick)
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
            }
        } else {
            // Paginated single-page or 2-column landscape spread with swipe & tap zones
            var dragAccum by remember { mutableStateOf(0f) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isRtl, preferences.pdfTapZones, pages.size, sectionIndex) {
                        detectTapGestures { offset ->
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
                            headerText = doc.book.title,
                            footerText = if (leftPage != null) "${leftIdx + 1} / ${pages.size}" else "",
                            horizontalPadding = marginHorizontalDp,
                            book = doc.epub,
                            imageCache = imageCache,
                            typography = typography,
                            palette = palette,
                            searchQuery = searchQuery,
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
                            headerText = chapterTitle,
                            footerText = if (rightPage != null) "${rightIdx + 1} / ${pages.size} · $overallPercent%" else "$overallPercent%",
                            horizontalPadding = marginHorizontalDp,
                            book = doc.epub,
                            imageCache = imageCache,
                            typography = typography,
                            palette = palette,
                            searchQuery = searchQuery,
                            onLinkClick = ::handleLinkClick,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                } else {
                    AndroidEpubPageColumn(
                        page = pages.getOrNull(pageInSection),
                        headerText = chapterTitle,
                        footerText = "${pageInSection + 1} / ${pages.size.coerceAtLeast(1)} · $overallPercent%",
                        horizontalPadding = marginHorizontalDp,
                        book = doc.epub,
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

        // Return anchor pill
        returnPosition?.let { (retSec, retFrac) ->
            Surface(
                color = Ink.Surface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, Ink.Accent.copy(alpha = 0.5f)),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = if (controls) 118.dp else 20.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clickable {
                            returnPosition = null
                            jumpToTarget(retSec, fraction = retFrac, recordReturn = false)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Symbols.Back, null, tint = Ink.Accent, modifier = Modifier.size(16.dp))
                    Text(t("Return", "Volver"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                }
            }
        }

        // Mini HUD when controls are hidden (only in Continuous mode; Paginated mode already shows page/percent footer)
        if (preferences.readerMiniHud && !controls && effectiveMode == ReadingMode.CONTINUOUS) {
            Surface(
                color = Ink.Surface.copy(alpha = 0.72f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            ) {
                Text(
                    "$overallPercent% · ${pageInSection + 1}/${pages.size.coerceAtLeast(1)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Text,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // Dimming overlay
        if (preferences.pdfDimming > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = preferences.pdfDimming)))
        }

        // Top overlay bar
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = Ink.Surface.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { activity.finish() }) {
                        Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(doc.book.title, style = MaterialTheme.typography.titleSmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(chapterTitle, style = MaterialTheme.typography.labelSmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { showSearch = true }) {
                        Icon(Symbols.Search, t("Search", "Buscar"), tint = Ink.Text)
                    }
                    IconButton(onClick = { vm.toggleBookmark(listOf(sectionIndex)) }) {
                        Icon(
                            Symbols.Bookmark,
                            t("Bookmark", "Marcador"),
                            tint = if (isCurrentBookmarked) Ink.Accent else Ink.Text,
                        )
                    }
                    IconButton(onClick = { showContents = true }) {
                        Icon(Symbols.Toc, t("Contents", "Contenido"), tint = Ink.Text)
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Symbols.Settings, t("Appearance", "Apariencia"), tint = Ink.Text)
                    }
                }
            }
        }

        // Bottom Foliate-style progress scrubber bar
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = Ink.Surface.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(chapterTitle, style = MaterialTheme.typography.labelSmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "${pageInSection + 1}/${pages.size.coerceAtLeast(1)} · $overallPercent%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = Ink.Text,
                        )
                    }
                    var scrubVal by remember(overallProgress) { mutableStateOf(overallProgress) }
                    Slider(
                        value = scrubVal,
                        onValueChange = { scrubVal = it },
                        onValueChangeFinished = {
                            val (secIdx, secFrac) = doc.epub.positionForOverallProgress(scrubVal)
                            jumpToTarget(secIdx, fraction = secFrac)
                        },
                        colors = SliderDefaults.colors(thumbColor = Ink.Accent, activeTrackColor = Ink.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    // Contents & Bookmarks Sheet
    if (showContents) {
        ReaderSheet(dismiss = { showContents = false }, fixedHeight = true) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = contentsTab == 0,
                        onClick = { contentsTab = 0 },
                        label = { Text(t("Contents", "Contenido")) },
                    )
                    FilterChip(
                        selected = contentsTab == 1,
                        onClick = { contentsTab = 1 },
                        label = { Text(t("Bookmarks (${bookmarks.size})", "Marcadores (${bookmarks.size})")) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (contentsTab == 0) {
                    val entries = doc.epub.toc
                    if (entries.isEmpty()) {
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemsIndexed(doc.epub.spine) { idx, _ ->
                                val active = idx == sectionIndex
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(idx, recordReturn = true)
                                        }
                                        .padding(12.dp),
                                ) {
                                    Text(t("Section ${idx + 1}", "Sección ${idx + 1}"), color = if (active) Ink.Accent else Ink.Text)
                                }
                            }
                        }
                    } else {
                        val activeToc = entries.indexOfFirst { it.section == sectionIndex && it.depth == 0 }
                            .takeIf { it >= 0 }
                            ?: entries.indexOfFirst { it.section == sectionIndex }
                                .takeIf { it >= 0 }
                            ?: entries.indexOfLast { it.section < sectionIndex }
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            itemsIndexed(entries) { idx, entry ->
                                val active = idx == activeToc
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(entry.section, anchor = entry.fragment, recordReturn = true)
                                        }
                                        .padding(start = (12 + entry.depth.coerceAtMost(4) * 16).dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
                                ) {
                                    Text(
                                        entry.label.ifBlank { t("Section ${entry.section + 1}", "Sección ${entry.section + 1}") },
                                        color = if (active) Ink.Accent else Ink.Text,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (bookmarks.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(t("No bookmarks yet.", "Aún no hay marcadores."), color = Ink.Muted)
                        }
                    } else {
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(bookmarks) { _, bm ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Ink.Raised)
                                        .clickable {
                                            showContents = false
                                            jumpToTarget(bm.page, recordReturn = true)
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(bm.label.ifBlank { t("Section ${bm.page + 1}", "Sección ${bm.page + 1}") }, color = Ink.Text, maxLines = 2)
                                        Text(t("Section ${bm.page + 1}", "Sección ${bm.page + 1}"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    IconButton(onClick = { vm.removeBookmark(bm.page) }) {
                                        Icon(Symbols.Close, t("Remove", "Eliminar"), tint = Ink.Muted)
                                    }
                                }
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
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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

    // Foliate-style Appearance & Typography Sheet
    if (showSettings) {
        ReaderSheet(dismiss = { showSettings = false }) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(t("Reading & Typography", "Lectura y tipografía"), style = MaterialTheme.typography.titleMedium, color = Ink.Text)

                // Reading Mode
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("Mode", "Modo"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            ReadingMode.BOOK to t("Paginated", "Paginado"),
                            ReadingMode.CONTINUOUS to t("Scrolled", "Continuo"),
                            ReadingMode.DOUBLE_PAGE to t("2 Columns", "2 columnas"),
                        ).forEach { (m, label) ->
                            FilterChip(
                                selected = mode == m,
                                onClick = { vm.changeMode(m, ReadingAnchor(sectionIndex, currentSectionFraction)) },
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Page Theme
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("Theme", "Tema"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PageTheme.entries.forEach { th ->
                            val active = preferences.pageTheme == th
                            val thPalette = EpubThemeColors.palette(th)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Ink.Raised)
                                    .clickable { vm.changePageTheme(th) }
                                    .padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.size(18.dp).clip(CircleShape).background(thPalette.pageBackground).border(1.2.dp, if (active) Ink.Accent else Ink.Line, CircleShape))
                                Text(th.label, style = MaterialTheme.typography.labelSmall, color = if (active) Ink.Accent else Ink.Text)
                            }
                        }
                    }
                }

                // Font family
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("Font", "Fuente"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EpubFontFamily.entries.forEach { fam ->
                            FilterChip(
                                selected = typography.fontFamily == fam,
                                onClick = { vm.setEpubFontFamily(fam.name) },
                                label = { Text(fam.label, fontFamily = fam.composeFamily) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Font size
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Font size", "Tamaño"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                        Text("${typography.clampedFontSizeSp.roundToInt()} pt", style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.setEpubFontSize(typography.clampedFontSizeSp - 1f) }) { Text("A−") }
                        Slider(
                            value = typography.clampedFontSizeSp,
                            onValueChange = { vm.setEpubFontSize(it) },
                            valueRange = 13f..32f,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = { vm.setEpubFontSize(typography.clampedFontSizeSp + 1f) }) { Text("A+") }
                    }
                }

                // Line spacing
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Line spacing", "Interlineado"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                        Text(String.format("%.2f×", typography.clampedLineHeight), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                    }
                    Slider(
                        value = typography.clampedLineHeight,
                        onValueChange = { vm.setEpubLineHeight(it) },
                        valueRange = 1.2f..2.1f,
                    )
                }

                // Margins
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("Margins", "Márgenes"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to t("Compact", "Compactos"), 1 to t("Balanced", "Equilibrados"), 2 to t("Wide", "Amplios")).forEach { (lvl, label) ->
                            FilterChip(
                                selected = typography.clampedMarginLevel == lvl,
                                onClick = { vm.setEpubMargins(lvl) },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Switches
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Justify text", "Justificar texto"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                    Switch(checked = typography.justify, onCheckedChange = { vm.setEpubJustify(it) })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Tap edges to turn pages", "Tocar bordes para pasar página"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                    Switch(checked = preferences.pdfTapZones, onCheckedChange = { vm.setTapZones(it) })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("2-column spread in landscape", "2 columnas en horizontal"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                    Switch(checked = preferences.pdfDoublePageLandscape, onCheckedChange = { vm.setDoublePageLandscape(it) })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Keep screen awake", "Mantener pantalla encendida"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                    Switch(checked = preferences.keepAwake, onCheckedChange = { vm.setKeepAwake(it) })
                }
            }
        }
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
}

@Composable
private fun AndroidEpubPageColumn(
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
                SelectionContainer {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy((typography.clampedFontSizeSp * 0.56f).dp),
                    ) {
                        page.slices.forEach { slice ->
                            AndroidEpubSliceView(slice, book, imageCache, typography, palette, searchQuery, onLinkClick)
                        }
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
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    when (slice) {
        is EpubPageSlice.Heading -> {
            AndroidEpubInteractiveText(
                text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                style = EpubPaginator.textStyleForHeading(slice.level, typography, palette.text),
                onLinkClick = onLinkClick,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            )
        }
        is EpubPageSlice.Paragraph -> {
            AndroidEpubInteractiveText(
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
                AndroidEpubInteractiveText(
                    text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                    style = EpubPaginator.textStyleForBody(typography, palette.mutedText, EpubTextAlign.START, indentFirstLine = false, italic = true),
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
                    text = EpubPaginator.applyLinkAndSearchStyling(slice.text, palette.link, searchQuery, palette.highlight),
                    style = EpubPaginator.textStyleForBody(typography, palette.text, EpubTextAlign.START),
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
    book: EpubBook,
    imageCache: MutableMap<String, ImageBitmap>,
    typography: EpubTypography,
    palette: EpubThemePalette,
    searchQuery: String,
    onLinkClick: (href: String, isNoteRef: Boolean, label: String) -> Unit,
) {
    when (block) {
        is EpubBlock.Heading -> AndroidEpubSliceView(EpubPageSlice.Heading(0, block.level, block.text), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Paragraph -> AndroidEpubSliceView(EpubPageSlice.Paragraph(0, block.text, block.indent, block.align, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Blockquote -> AndroidEpubSliceView(EpubPageSlice.Blockquote(0, block.text, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.ListItem -> AndroidEpubSliceView(EpubPageSlice.ListItem(0, block.marker, block.depth, block.text, false), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.CodeBlock -> AndroidEpubSliceView(EpubPageSlice.CodeBlock(0, block.text), book, imageCache, typography, palette, searchQuery, onLinkClick)
        is EpubBlock.Image -> AndroidEpubImageBlock(book, imageCache, block.resourcePath, block.alt, block.caption, 360.dp, palette)
        is EpubBlock.Table -> AndroidEpubTableBlock(block.rows, block.hasHeader, typography, palette)
        is EpubBlock.HorizontalRule -> HorizontalDivider(Modifier.padding(vertical = 10.dp), color = palette.rule)
    }
}

@Composable
private fun AndroidEpubInteractiveText(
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
