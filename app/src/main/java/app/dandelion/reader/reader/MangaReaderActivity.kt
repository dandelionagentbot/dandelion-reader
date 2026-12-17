package app.dandelion.reader.reader

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dandelion.reader.data.*
import app.dandelion.reader.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

class MangaReaderActivity : ComponentActivity() {
    internal val volumeKeyEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { DandelionTheme { MangaReaderScreen(this) } }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeKeyEvents.tryEmit(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

private class MangaBarsState {
    var visible: Boolean? = null
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun MangaReaderScreen(
    activity: MangaReaderActivity,
    vm: MangaReaderViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scope = rememberCoroutineScope()

    var controls by rememberSaveable { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var slider by remember { mutableStateOf<Float?>(null) }
    val barsState = remember { MangaBarsState() }

    val effectiveMode = if (
        isLandscape && prefs.mangaDoublePageLandscape &&
        (state.readerMode == MangaReaderMode.PAGED_RTL || state.readerMode == MangaReaderMode.PAGED_LTR)
    ) {
        MangaReaderMode.DOUBLE_PAGE
    } else {
        state.readerMode
    }

    val backgroundColor = when (prefs.mangaReaderBackground) {
        MangaBackground.INK -> Ink.Background
        MangaBackground.BLACK -> Color.Black
        MangaBackground.GRAY -> Color(0xFF1E2224)
    }

    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    LaunchedEffect(controls) { if (!controls) slider = null }

    DisposableEffect(prefs.keepAwake) {
        if (prefs.keepAwake) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForeground()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> vm.onBackground()
                else -> Unit
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            vm.onBackground()
            lifecycle.lifecycle.removeObserver(observer)
        }
    }

    SideEffect {
        val visible = controls || state.error != null
        if (barsState.visible != visible) {
            barsState.visible = visible
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsetsCompat.Type.systemBars())
            else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    // Scroll / pager jump trigger for scrubber & volume keys.
    val jumpRequests = remember { MutableSharedFlow<Int>(extraBufferCapacity = 8) }

    Box(Modifier.fillMaxSize().background(backgroundColor)) {
        when {
            state.error != null -> Column(
                Modifier.align(Alignment.Center).safeDrawingPadding().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Unable to open chapter", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                Spacer(Modifier.height(12.dp))
                Text(state.error.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { activity.finish() }, shape = RoundedCornerShape(14.dp)) { Text("Back") }
                    Button(onClick = vm::retryChapter, shape = RoundedCornerShape(14.dp)) { Text("Retry") }
                }
            }

            state.loadingChapter || state.pages.isEmpty() -> Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Ink.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    state.currentChapter?.name ?: "Loading chapter…",
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            effectiveMode == MangaReaderMode.WEBTOON -> {
                WebtoonReaderCanvas(
                    chapterId = state.currentChapter?.id.orEmpty(),
                    pages = state.pages,
                    initialPage = state.currentPage,
                    sidePaddingDp = prefs.mangaWebtoonSidePadding,
                    cropBorders = prefs.mangaCropBorders,
                    bitmapCache = vm.bitmapCache,
                    hasPrevChapter = state.hasPrevChapter,
                    hasNextChapter = state.hasNextChapter,
                    prevChapterName = state.prevChapterName,
                    nextChapterName = state.nextChapterName,
                    onPageVisible = vm::onPageChanged,
                    onRetryPage = vm::retryPage,
                    onToggleControls = { controls = !controls },
                    onPrevChapter = vm::loadPreviousChapter,
                    onNextChapter = vm::loadNextChapter,
                    jumpRequests = jumpRequests,
                    volumeKeyEvents = activity.volumeKeyEvents,
                )
            }

            else -> {
                PagedReaderCanvas(
                    chapterId = state.currentChapter?.id.orEmpty(),
                    mode = effectiveMode,
                    pages = state.pages,
                    initialPage = state.currentPage,
                    tapZones = prefs.mangaTapZones,
                    cropBorders = prefs.mangaCropBorders,
                    bitmapCache = vm.bitmapCache,
                    hasPrevChapter = state.hasPrevChapter,
                    hasNextChapter = state.hasNextChapter,
                    onPageChanged = vm::onPageChanged,
                    onRetryPage = vm::retryPage,
                    onToggleControls = { controls = !controls },
                    onPrevChapter = vm::loadPreviousChapter,
                    onNextChapter = vm::loadNextChapter,
                    jumpRequests = jumpRequests,
                    volumeKeyEvents = activity.volumeKeyEvents,
                )
            }
        }

        // Brightness dimming filter overlay (non-touch-intercepting).
        if (prefs.mangaDimming > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = prefs.mangaDimming.coerceIn(0f, 0.75f))))
        }

        // Top translucent Ink HUD
        AnimatedVisibility(
            visible = controls && state.currentChapter != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(130)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(color = Ink.Background.copy(alpha = .95f)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp)
                        .heightIn(min = 60.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ activity.finish() }) {
                        Icon(Symbols.Back, "Back", tint = Ink.Text)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(
                            state.series?.title.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                state.currentChapter?.name.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (prefs.mangaIncognito) {
                                Surface(
                                    color = Ink.Warm.copy(alpha = .18f),
                                    shape = RoundedCornerShape(6.dp),
                                ) {
                                    Text(
                                        "Incognito",
                                        color = Ink.Warm,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            if (state.offlineChapter) {
                                Surface(
                                    color = Ink.Accent.copy(alpha = .15f),
                                    shape = RoundedCornerShape(6.dp),
                                ) {
                                    Text(
                                        "Offline",
                                        color = Ink.Accent,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                    IconButton(vm::toggleBookmarkCurrentChapter) {
                        Icon(
                            Symbols.Bookmark,
                            "Bookmark chapter",
                            tint = if (state.currentChapter?.isBookmarked == true) Ink.Warm else Ink.Muted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton({ showChapters = true }) {
                        Icon(Symbols.Toc, "Chapters", tint = Ink.Text, modifier = Modifier.size(21.dp))
                    }
                }
            }
        }

        // Bottom translucent Ink HUD
        AnimatedVisibility(
            visible = controls && state.currentChapter != null && state.pages.isNotEmpty(),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(130)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val pageCount = state.pages.size
            val activePage = (slider?.roundToInt() ?: state.currentPage).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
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
                        IconButton(
                            onClick = vm::loadPreviousChapter,
                            enabled = state.hasPrevChapter,
                        ) {
                            Icon(
                                Symbols.Back,
                                "Previous chapter",
                                tint = if (state.hasPrevChapter) Ink.Text else Ink.Muted.copy(alpha = .35f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            "${activePage + 1} / $pageCount",
                            color = Ink.Text,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton({ showSettings = true }) {
                            Icon(
                                when (effectiveMode) {
                                    MangaReaderMode.WEBTOON -> Symbols.Webtoon
                                    MangaReaderMode.DOUBLE_PAGE -> Symbols.DoublePage
                                    else -> Symbols.Book
                                },
                                null,
                                Modifier.size(17.dp),
                                tint = Ink.Accent,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(effectiveMode.label, color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton({ showSettings = true }) {
                            Icon(Symbols.Settings, "Reader settings", tint = Ink.Text, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = vm::loadNextChapter,
                            enabled = state.hasNextChapter,
                        ) {
                            Icon(
                                Symbols.Forward,
                                "Next chapter",
                                tint = if (state.hasNextChapter) Ink.Text else Ink.Muted.copy(alpha = .35f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Slider(
                        value = slider ?: state.currentPage.toFloat(),
                        onValueChange = { slider = it },
                        onValueChangeFinished = {
                            val target = slider?.roundToInt()?.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                            slider = null
                            if (target != null) {
                                vm.onPageChanged(target)
                                scope.launch { jumpRequests.emit(target) }
                            }
                        },
                        valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                        enabled = pageCount > 1,
                        thumb = { Box(Modifier.size(12.dp).background(if (pageCount > 1) Ink.Accent else Ink.Muted, CircleShape)) },
                        track = {
                            val frac = ((slider ?: state.currentPage.toFloat()) / (pageCount - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
                            Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line, CircleShape)) {
                                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(Ink.Accent, CircleShape))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = "Manga page scrubber" },
                    )
                }
            }
        }
    }

    if (showChapters) {
        MangaChapterPickerSheet(
            chapters = state.chapters.asReversed(),
            currentChapterId = state.currentChapter?.id,
            onSelect = { ch ->
                showChapters = false
                vm.loadChapter(ch.id, startPageOverride = 0)
            },
            dismiss = { showChapters = false },
        )
    }

    if (showSettings) {
        MangaReaderSettingsSheet(
            mode = state.readerMode,
            prefs = prefs,
            onMode = vm::setReaderMode,
            onBackground = vm::setBackground,
            onTapZones = vm::setTapZones,
            onSidePadding = vm::setWebtoonSidePadding,
            onCropBorders = vm::setCropBorders,
            onDimming = vm::setDimming,
            onKeepAwake = vm::setKeepAwake,
            onPreload = vm::setPreloadPages,
            onDoublePageLandscape = vm::setDoublePageLandscape,
            onIncognito = vm::setIncognito,
            dismiss = { showSettings = false },
        )
    }
}

@Composable
private fun WebtoonReaderCanvas(
    chapterId: String,
    pages: List<MangaPageEntry>,
    initialPage: Int,
    sidePaddingDp: Int,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    prevChapterName: String?,
    nextChapterName: String?,
    onPageVisible: (Int) -> Unit,
    onRetryPage: (Int) -> Unit,
    onToggleControls: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    jumpRequests: MutableSharedFlow<Int>,
    volumeKeyEvents: MutableSharedFlow<Int>,
) {
    val listState: LazyListState = remember(chapterId) { LazyListState(firstVisibleItemIndex = initialPage.coerceAtLeast(0)) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val containerSize = LocalWindowInfo.current.containerSize
    val screenWidthPx = containerSize.width.coerceAtLeast(360)
    val screenHeightPx = containerSize.height.coerceAtLeast(640)

    // Mid-scroll pinch-to-zoom state that preserves silky native 1-finger vertical scrolling at 1x.
    var zoom by remember(chapterId) { mutableFloatStateOf(1f) }
    var panX by remember(chapterId) { mutableFloatStateOf(0f) }

    // Build flat slice items so >4096px tall strips render seamlessly across multiple GPU-safe tiles.
    val sliceItems = remember(pages) {
        buildList {
            for (page in pages) {
                if (page.isReady && page.widthPx > 0 && page.heightPx > 0) {
                    val slices = MangaImageTiling.computeStripSlices(page.index, page.widthPx, page.heightPx)
                    slices.forEach { slice -> add(WebtoonRowItem.Slice(page, slice)) }
                } else {
                    add(WebtoonRowItem.Placeholder(page))
                }
            }
        }
    }

    LaunchedEffect(listState, sliceItems) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { rowIdx ->
                val item = sliceItems.getOrNull(rowIdx)
                val pageIdx = when (item) {
                    is WebtoonRowItem.Slice -> item.page.index
                    is WebtoonRowItem.Placeholder -> item.page.index
                    null -> return@collect
                }
                onPageVisible(pageIdx)
            }
    }

    LaunchedEffect(jumpRequests, sliceItems) {
        jumpRequests.collect { targetPage ->
            val rowIdx = sliceItems.indexOfFirst {
                when (it) {
                    is WebtoonRowItem.Slice -> it.page.index == targetPage
                    is WebtoonRowItem.Placeholder -> it.page.index == targetPage
                }
            }
            if (rowIdx >= 0) listState.scrollToItem(rowIdx)
        }
    }

    LaunchedEffect(volumeKeyEvents, listState, screenHeightPx) {
        volumeKeyEvents.collect { code ->
            val stepPx = screenHeightPx * 0.72f
            val delta = if (code == KeyEvent.KEYCODE_VOLUME_DOWN) stepPx else -stepPx
            scope.launch { listState.animateScrollBy(delta) }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(chapterId) {
                detectTapGestures(
                    onTap = { onToggleControls() },
                    onDoubleTap = {
                        if (zoom > 1.05f) {
                            zoom = 1f
                            panX = 0f
                        } else {
                            zoom = 2f
                        }
                    },
                )
            }
            .pointerInput(chapterId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextZoom = (zoom * zoomChange).coerceIn(1f, 3.5f)
                            zoom = nextZoom
                            val maxPanX = ((size.width * (nextZoom - 1f)) / 2f).coerceAtLeast(0f)
                            panX = if (nextZoom <= 1.02f) 0f else (panX + panChange.x).coerceIn(-maxPanX, maxPanX)
                            event.changes.forEach { it.consume() }
                        } else if (zoom > 1.02f && pressed == 1) {
                            val panChange = event.calculatePan()
                            if (abs(panChange.x) > abs(panChange.y) * 0.6f) {
                                val maxPanX = ((size.width * (zoom - 1f)) / 2f).coerceAtLeast(0f)
                                panX = (panX + panChange.x).coerceIn(-maxPanX, maxPanX)
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = panX
                },
            verticalArrangement = Arrangement.spacedBy(0.dp),
            contentPadding = PaddingValues(horizontal = sidePaddingDp.dp),
        ) {
            if (hasPrevChapter) {
                item(key = "prev-chapter-header", contentType = "transition") {
                    ChapterTransitionCard(
                        eyebrow = "PREVIOUS CHAPTER",
                        title = prevChapterName ?: "Previous chapter",
                        actionLabel = "Go to previous",
                        onClick = onPrevChapter,
                    )
                }
            }
            items(
                items = sliceItems,
                key = { row ->
                    when (row) {
                        is WebtoonRowItem.Slice -> "slice:${row.slice.key}"
                        is WebtoonRowItem.Placeholder -> "placeholder:${row.page.index}"
                    }
                },
                contentType = { row ->
                    when (row) {
                        is WebtoonRowItem.Slice -> "slice"
                        is WebtoonRowItem.Placeholder -> "placeholder"
                    }
                },
            ) { row ->
                when (row) {
                    is WebtoonRowItem.Slice -> {
                        WebtoonSliceTile(
                            chapterId = chapterId,
                            page = row.page,
                            slice = row.slice,
                            targetWidthPx = (screenWidthPx - with(density) { (sidePaddingDp * 2).dp.roundToPx() }).coerceAtLeast(360),
                            cropBorders = cropBorders,
                            bitmapCache = bitmapCache,
                        )
                    }
                    is WebtoonRowItem.Placeholder -> {
                        MangaPagePlaceholder(
                            page = row.page,
                            modifier = Modifier.fillMaxWidth().height(380.dp),
                            onRetry = { onRetryPage(row.page.index) },
                        )
                    }
                }
            }
            item(key = "next-chapter-footer", contentType = "transition") {
                if (hasNextChapter) {
                    ChapterTransitionCard(
                        eyebrow = "UP NEXT",
                        title = nextChapterName ?: "Next chapter",
                        actionLabel = "Continue to next chapter",
                        onClick = onNextChapter,
                    )
                } else {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp, horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("You're caught up on this series.", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private sealed interface WebtoonRowItem {
    data class Slice(val page: MangaPageEntry, val slice: ImageStripSlice) : WebtoonRowItem
    data class Placeholder(val page: MangaPageEntry) : WebtoonRowItem
}

@Composable
private fun WebtoonSliceTile(
    chapterId: String,
    page: MangaPageEntry,
    slice: ImageStripSlice,
    targetWidthPx: Int,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
) {
    val file = page.file ?: return
    val cacheKey = "$chapterId:${slice.key}:$targetWidthPx:$cropBorders"
    var bitmap by remember(cacheKey) { mutableStateOf(bitmapCache.get(cacheKey)) }

    LaunchedEffect(cacheKey, file.path) {
        if (bitmap == null) {
            val decoded = withContext(Dispatchers.IO) {
                MangaImageTiling.decodeSliceBitmap(file, slice, targetWidthPx, cropBorders)
            }
            if (decoded != null) {
                bitmapCache.put(cacheKey, decoded)
                bitmap = decoded
            }
        }
    }

    val ratio = bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1).toFloat() }
        ?: slice.aspectRatio.coerceIn(0.15f, 4f)

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ratio),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Page ${page.index + 1}",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            CircularProgressIndicator(Modifier.size(20.dp), color = Ink.Accent.copy(alpha = .5f), strokeWidth = 1.6.dp)
        }
    }
}

@Composable
private fun PagedReaderCanvas(
    chapterId: String,
    mode: MangaReaderMode,
    pages: List<MangaPageEntry>,
    initialPage: Int,
    tapZones: Boolean,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    onPageChanged: (Int) -> Unit,
    onRetryPage: (Int) -> Unit,
    onToggleControls: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    jumpRequests: MutableSharedFlow<Int>,
    volumeKeyEvents: MutableSharedFlow<Int>,
) {
    val isRtl = mode == MangaReaderMode.PAGED_RTL || mode == MangaReaderMode.DOUBLE_PAGE
    val spreads = remember(mode, pages) {
        if (mode == MangaReaderMode.DOUBLE_PAGE) {
            MangaImageTiling.pairDoublePages(pages.map { it.widthPx to it.heightPx })
        } else {
            pages.indices.map { DoublePageSpread(listOf(it)) }
        }
    }
    val initialSlot = remember(chapterId, mode) {
        spreads.indexOfFirst { initialPage in it.pageIndices }.coerceAtLeast(0)
    }
    val pagerState: PagerState = rememberPagerState(initialPage = initialSlot) { spreads.size }
    val scope = rememberCoroutineScope()

    val navigateForward: () -> Unit = {
        if (pagerState.currentPage < spreads.lastIndex) {
            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
        } else if (hasNextChapter) {
            onNextChapter()
        }
    }
    val navigateBackward: () -> Unit = {
        if (pagerState.currentPage > 0) {
            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
        } else if (hasPrevChapter) {
            onPrevChapter()
        }
    }

    LaunchedEffect(pagerState, spreads) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { slot ->
                spreads.getOrNull(slot)?.primaryPage?.let(onPageChanged)
            }
    }

    LaunchedEffect(jumpRequests, spreads) {
        jumpRequests.collect { targetPage ->
            val slot = spreads.indexOfFirst { targetPage in it.pageIndices }
            if (slot >= 0 && slot != pagerState.currentPage) {
                pagerState.scrollToPage(slot)
            }
        }
    }

    LaunchedEffect(volumeKeyEvents, pagerState, spreads) {
        volumeKeyEvents.collect { code ->
            if (code == KeyEvent.KEYCODE_VOLUME_DOWN) navigateForward() else navigateBackward()
        }
    }

    var pageZoomed by remember(chapterId) { mutableStateOf(false) }

    HorizontalPager(
        state = pagerState,
        reverseLayout = isRtl,
        beyondViewportPageCount = 2,
        userScrollEnabled = !pageZoomed,
        key = { slot -> "$chapterId:${spreads[slot].pageIndices.joinToString("-")}" },
        modifier = Modifier.fillMaxSize(),
    ) { slot ->
        val spread = spreads[slot]
        ZoomableSpreadPage(
            chapterId = chapterId,
            spread = spread,
            pages = pages,
            isRtl = isRtl,
            tapZones = tapZones,
            cropBorders = cropBorders,
            bitmapCache = bitmapCache,
            onZoomChanged = { zoomed -> pageZoomed = zoomed },
            onRetryPage = onRetryPage,
            onTapLeft = { if (isRtl) navigateForward() else navigateBackward() },
            onTapRight = { if (isRtl) navigateBackward() else navigateForward() },
            onTapCenter = onToggleControls,
        )
    }
}

@Composable
private fun ZoomableSpreadPage(
    chapterId: String,
    spread: DoublePageSpread,
    pages: List<MangaPageEntry>,
    isRtl: Boolean,
    tapZones: Boolean,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
    onZoomChanged: (Boolean) -> Unit,
    onRetryPage: (Int) -> Unit,
    onTapLeft: () -> Unit,
    onTapRight: () -> Unit,
    onTapCenter: () -> Unit,
) {
    var scale by remember(chapterId, spread) { mutableFloatStateOf(1f) }
    var offset by remember(chapterId, spread) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(scale) { onZoomChanged(scale > 1.04f) }

    val orderedIndices = if (isRtl && spread.pageIndices.size == 2) spread.pageIndices.asReversed() else spread.pageIndices

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(chapterId, spread, tapZones, isRtl) {
                detectTapGestures(
                    onDoubleTap = { tapPos ->
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.25f
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val maxX = (size.width * (scale - 1f)) / 2f
                            val maxY = (size.height * (scale - 1f)) / 2f
                            offset = Offset(
                                ((cx - tapPos.x) * (scale - 1f)).coerceIn(-maxX, maxX),
                                ((cy - tapPos.y) * (scale - 1f)).coerceIn(-maxY, maxY),
                            )
                        }
                    },
                    onTap = { tapPos ->
                        if (!tapZones) {
                            onTapCenter()
                        } else {
                            val fracX = tapPos.x / size.width.coerceAtLeast(1)
                            when {
                                fracX < 0.28f -> onTapLeft()
                                fracX > 0.72f -> onTapRight()
                                else -> onTapCenter()
                            }
                        }
                    },
                )
            }
            .pointerInput(chapterId, spread) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                            scale = nextScale
                            if (nextScale <= 1.02f) {
                                offset = Offset.Zero
                            } else {
                                val maxX = (size.width * (nextScale - 1f)) / 2f
                                val maxY = (size.height * (nextScale - 1f)) / 2f
                                offset = Offset(
                                    (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offset.y + panChange.y).coerceIn(-maxY, maxY),
                                )
                            }
                            event.changes.forEach { it.consume() }
                        } else if (scale > 1.04f && pressed == 1) {
                            val panChange = event.calculatePan()
                            val maxX = (size.width * (scale - 1f)) / 2f
                            val maxY = (size.height * (scale - 1f)) / 2f
                            offset = Offset(
                                (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                (offset.y + panChange.y).coerceIn(-maxY, maxY),
                            )
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            orderedIndices.forEach { idx ->
                val page = pages.getOrNull(idx) ?: return@forEach
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    if (page.isReady && page.file != null) {
                        DecodedPageImage(
                            chapterId = chapterId,
                            page = page,
                            cropBorders = cropBorders,
                            bitmapCache = bitmapCache,
                        )
                    } else {
                        MangaPagePlaceholder(
                            page = page,
                            modifier = Modifier.fillMaxSize(),
                            onRetry = { onRetryPage(page.index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DecodedPageImage(
    chapterId: String,
    page: MangaPageEntry,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
) {
    val file = page.file ?: return
    val cacheKey = "$chapterId:page:${page.index}:$cropBorders"
    var bitmap by remember(cacheKey) { mutableStateOf(bitmapCache.get(cacheKey)) }

    LaunchedEffect(cacheKey, file.path) {
        if (bitmap == null) {
            val decoded = withContext(Dispatchers.IO) {
                MangaImageTiling.decodePageBitmap(file, maxSidePx = 2400, cropBorders = cropBorders)
            }
            if (decoded != null) {
                bitmapCache.put(cacheKey, decoded)
                bitmap = decoded
            }
        }
    }

    val bmp = bitmap
    if (bmp != null && !bmp.isRecycled) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "Page ${page.index + 1}",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        CircularProgressIndicator(Modifier.size(24.dp), color = Ink.Accent, strokeWidth = 2.dp)
    }
}

@Composable
private fun MangaPagePlaceholder(
    page: MangaPageEntry,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (page.error != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text("Page ${page.index + 1} failed to load", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(12.dp)) {
                    Text("Retry", style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Ink.Accent.copy(alpha = .75f), strokeWidth = 1.8.dp)
                Spacer(Modifier.height(8.dp))
                Text("${page.index + 1}", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ChapterTransitionCard(
    eyebrow: String,
    title: String,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Ink.Surface)
            .border(.5.dp, Ink.Line, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(eyebrow, color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))
        Text(title, color = Ink.Text, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.Background),
        ) {
            Text(actionLabel)
            Spacer(Modifier.width(8.dp))
            Icon(Symbols.Forward, null, Modifier.size(16.dp))
        }
    }
}

@Composable
private fun MangaChapterPickerSheet(
    chapters: List<MangaChapterEntity>,
    currentChapterId: String?,
    onSelect: (MangaChapterEntity) -> Unit,
    dismiss: () -> Unit,
) {
    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Chapters", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                items(chapters, key = { it.id }, contentType = { "chapter" }) { chapter ->
                    val current = chapter.id == currentChapterId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(chapter) }
                            .padding(vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                chapter.name,
                                color = when {
                                    current -> Ink.Accent
                                    chapter.isRead -> Ink.Muted
                                    else -> Ink.Text
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildList {
                                if (chapter.scanlator.isNotBlank()) add(chapter.scanlator)
                                if (chapter.isDownloaded) add("Offline")
                                if (!chapter.isRead && chapter.lastPageRead > 0) add("Page ${chapter.lastPageRead + 1}")
                            }.joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(sub, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (chapter.isBookmarked) {
                            Icon(Symbols.Bookmark, null, Modifier.size(16.dp).padding(end = 4.dp), tint = Ink.Warm)
                        }
                        if (current) {
                            Icon(Symbols.Check, "Current chapter", Modifier.size(18.dp), tint = Ink.Accent)
                        }
                    }
                    HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                }
            }
        }
    }
}

@Composable
private fun MangaReaderSettingsSheet(
    mode: MangaReaderMode,
    prefs: AppPreferences,
    onMode: (MangaReaderMode) -> Unit,
    onBackground: (MangaBackground) -> Unit,
    onTapZones: (Boolean) -> Unit,
    onSidePadding: (Int) -> Unit,
    onCropBorders: (Boolean) -> Unit,
    onDimming: (Float) -> Unit,
    onKeepAwake: (Boolean) -> Unit,
    onPreload: (Int) -> Unit,
    onDoublePageLandscape: (Boolean) -> Unit,
    onIncognito: (Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    ReaderSheet(dismiss) {
        Text("Reader settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 10.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text("Reading mode (saved for this series)", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MangaReaderMode.entries.forEach { choice ->
                    FilterChip(
                        selected = choice == mode,
                        onClick = { onMode(choice) },
                        label = { Text(choice.label) },
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text("Background", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().background(Ink.Raised, RoundedCornerShape(12.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MangaBackground.entries.forEach { bg ->
                    val active = bg == prefs.mangaReaderBackground
                    Surface(
                        onClick = { onBackground(bg) },
                        modifier = Modifier.weight(1f).heightIn(min = 42.dp).semantics { selected = active },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) Ink.Accent.copy(alpha = .15f) else Ink.Raised,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(bg.label, color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            if (mode == MangaReaderMode.WEBTOON) {
                Spacer(Modifier.height(18.dp))
                Text("Webtoon side padding", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "None", 12 to "Small", 24 to "Medium", 36 to "Wide").forEach { (dpVal, label) ->
                        FilterChip(
                            selected = prefs.mangaWebtoonSidePadding == dpVal,
                            onClick = { onSidePadding(dpVal) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Brightness dimming", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text("${(prefs.mangaDimming * 100).roundToInt()}%", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Slider(
                value = prefs.mangaDimming,
                onValueChange = onDimming,
                valueRange = 0f..0.75f,
            )

            Spacer(Modifier.height(8.dp))
            Text("Preload pages ahead (${prefs.mangaPreloadPages})", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 3, 5, 8).forEach { count ->
                    FilterChip(
                        selected = prefs.mangaPreloadPages == count,
                        onClick = { onPreload(count) },
                        label = { Text("$count") },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            SettingsSwitchRow("Tap zones", "Tap left/right edges to turn pages", prefs.mangaTapZones, onTapZones)
            SettingsSwitchRow("Crop borders", "Trim solid white or black edges", prefs.mangaCropBorders, onCropBorders)
            SettingsSwitchRow("Double-page in landscape", "Auto-pair pages side-by-side on wide screens", prefs.mangaDoublePageLandscape, onDoublePageLandscape)
            SettingsSwitchRow("Keep screen awake", "Prevent display sleep while reading", prefs.keepAwake, onKeepAwake)
            SettingsSwitchRow("Incognito mode", "Pause history & progress sync", prefs.mangaIncognito, onIncognito)
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
