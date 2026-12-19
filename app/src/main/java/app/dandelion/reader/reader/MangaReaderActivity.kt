package app.dandelion.reader.reader

import android.animation.ValueAnimator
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
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class MangaReaderActivity : ComponentActivity() {
    internal val volumeKeyEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    @Volatile internal var volumeKeyNavEnabled: Boolean = true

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
        if (volumeKeyNavEnabled && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            volumeKeyEvents.tryEmit(keyCode)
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
    var showModeMenu by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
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
        MangaBackground.DARK_INK -> Color(0xFF0D1011)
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
        activity.volumeKeyNavEnabled = prefs.volumeKeyNavigation
        val visible = controls || state.error != null
        if (barsState.visible != visible) {
            barsState.visible = visible
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsetsCompat.Type.systemBars())
            else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    // Scroll / pager jump trigger for scrubber & volume keys (chapterId to pageIndex).
    val jumpRequests = remember { MutableSharedFlow<Pair<String, Int>>(extraBufferCapacity = 8) }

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

            state.loadingChapter || state.loadedChapters.isEmpty() -> Column(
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
                    streamGeneration = state.streamGeneration,
                    loadedChapters = state.loadedChapters,
                    initialFocusChapterId = state.initialFocusChapterId ?: state.currentChapter?.id.orEmpty(),
                    initialFocusPage = state.initialFocusPage,
                    sidePaddingDp = prefs.mangaWebtoonSidePadding,
                    cropBorders = prefs.mangaCropBorders,
                    bitmapCache = vm.bitmapCache,
                    streamPrevChapter = state.streamPrevChapter,
                    streamNextChapter = state.streamNextChapter,
                    loadingNextChapter = state.loadingNextChapter,
                    nextChapterError = state.nextChapterError,
                    onPageVisible = vm::onStreamPageVisible,
                    onChapterCompleted = vm::markChapterCompleted,
                    onPreloadNext = vm::preloadNextChapterInStream,
                    onRetryPage = vm::retryPage,
                    onToggleControls = { controls = !controls },
                    onLoadPreviousAtEnd = { vm.loadPreviousChapter(startAtEnd = true) },
                    onTargetWidthChanged = vm::setWebtoonTargetWidthPx,
                    jumpRequests = jumpRequests,
                    volumeKeyEvents = activity.volumeKeyEvents,
                )
            }

            else -> {
                PagedReaderCanvas(
                    streamGeneration = state.streamGeneration,
                    mode = effectiveMode,
                    loadedChapters = state.loadedChapters,
                    initialFocusChapterId = state.initialFocusChapterId ?: state.currentChapter?.id.orEmpty(),
                    initialFocusPage = state.initialFocusPage,
                    tapZones = prefs.mangaTapZones,
                    cropBorders = prefs.mangaCropBorders,
                    bitmapCache = vm.bitmapCache,
                    streamPrevChapter = state.streamPrevChapter,
                    streamNextChapter = state.streamNextChapter,
                    loadingNextChapter = state.loadingNextChapter,
                    nextChapterError = state.nextChapterError,
                    onPageChanged = vm::onStreamPageVisible,
                    onChapterCompleted = vm::markChapterCompleted,
                    onPreloadNext = vm::preloadNextChapterInStream,
                    onRetryPage = vm::retryPage,
                    onToggleControls = { controls = !controls },
                    onLoadPreviousAtEnd = { vm.loadPreviousChapter(startAtEnd = true) },
                    jumpRequests = jumpRequests,
                    volumeKeyEvents = activity.volumeKeyEvents,
                )
            }
        }

        // Brightness dimming filter overlay (non-touch-intercepting).
        if (prefs.mangaDimming > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = prefs.mangaDimming.coerceIn(0f, 0.75f))))
        }

        // Subtle always-on mini-HUD (when enabled in Global Settings and full controls are hidden)
        if (prefs.readerMiniHud && !controls && state.currentChapter != null && state.pages.isNotEmpty()) {
            ReaderMiniHud(
                progressText = "${state.currentPage + 1}/${state.pages.size}",
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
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
                            onClick = { vm.loadPreviousChapter(startAtEnd = false) },
                            enabled = state.hasPrevChapter,
                        ) {
                            Icon(
                                Symbols.Back,
                                "Previous chapter",
                                tint = if (state.hasPrevChapter) Ink.Text else Ink.Muted.copy(alpha = .35f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        TextButton(
                            onClick = { showJump = true },
                            enabled = pageCount > 1,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "${activePage + 1} / $pageCount",
                                color = Ink.Text,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Box {
                            TextButton({ showModeMenu = true }) {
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
                            DropdownMenu(
                                expanded = showModeMenu,
                                onDismissRequest = { showModeMenu = false },
                                containerColor = Ink.Raised,
                            ) {
                                MangaReaderMode.entries.forEach { choice ->
                                    val isSelected = choice == state.readerMode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                choice.label,
                                                color = if (isSelected) Ink.Accent else Ink.Text,
                                            )
                                        },
                                        trailingIcon = if (isSelected) {
                                            { Icon(Symbols.Check, null, Modifier.size(16.dp), tint = Ink.Accent) }
                                        } else null,
                                        onClick = {
                                            showModeMenu = false
                                            vm.setReaderMode(choice)
                                        },
                                    )
                                }
                            }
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

                    val isRtlScrubber = effectiveMode == MangaReaderMode.PAGED_RTL || effectiveMode == MangaReaderMode.DOUBLE_PAGE
                    val scrubberDirection = if (isRtlScrubber) LayoutDirection.Rtl else LocalLayoutDirection.current
                    CompositionLocalProvider(LocalLayoutDirection provides scrubberDirection) {
                        Slider(
                            value = slider ?: state.currentPage.toFloat(),
                            onValueChange = { slider = it },
                            onValueChangeFinished = {
                                val target = slider?.roundToInt()?.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                                slider = null
                                if (target != null) {
                                    val activeChapterId = state.currentChapter?.id.orEmpty()
                                    vm.onStreamPageVisible(activeChapterId, target)
                                    scope.launch { jumpRequests.emit(activeChapterId to target) }
                                }
                            },
                            valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                            enabled = pageCount > 1,
                            thumb = { Box(Modifier.size(12.dp).background(if (pageCount > 1) Ink.Accent else Ink.Muted, CircleShape)) },
                            track = {
                                val frac = ((slider ?: state.currentPage.toFloat()) / (pageCount - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
                                Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line, CircleShape), contentAlignment = Alignment.CenterStart) {
                                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(Ink.Accent, CircleShape))
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = "Manga page scrubber" },
                        )
                    }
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

    if (showJump && state.pages.isNotEmpty()) {
        val pageCount = state.pages.size
        var pageText by remember { mutableStateOf((state.currentPage + 1).toString()) }
        val valid = pageText.toIntOrNull()?.let { it in 1..pageCount } == true
        val jump = {
            pageText.toIntOrNull()?.takeIf { it in 1..pageCount }?.let { oneBased ->
                val target = oneBased - 1
                val activeChapterId = state.currentChapter?.id.orEmpty()
                vm.onStreamPageVisible(activeChapterId, target)
                scope.launch { jumpRequests.emit(activeChapterId to target) }
                showJump = false
            }
        }
        AlertDialog(
            onDismissRequest = { showJump = false },
            title = { Text("Go to page") },
            text = {
                OutlinedTextField(
                    value = pageText,
                    onValueChange = { pageText = it.filter(Char::isDigit).take(6) },
                    label = { Text("Page 1–$pageCount") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { jump() }),
                )
            },
            confirmButton = { TextButton({ jump() }, enabled = valid) { Text("Go") } },
            dismissButton = { TextButton({ showJump = false }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
private fun WebtoonReaderCanvas(
    streamGeneration: Int,
    loadedChapters: List<LoadedChapterBlock>,
    initialFocusChapterId: String,
    initialFocusPage: Int,
    sidePaddingDp: Int,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
    streamPrevChapter: MangaChapterEntity?,
    streamNextChapter: MangaChapterEntity?,
    loadingNextChapter: Boolean,
    nextChapterError: String?,
    onPageVisible: (String, Int, Int, Boolean?) -> Unit,
    onChapterCompleted: (String) -> Unit,
    onPreloadNext: () -> Unit,
    onRetryPage: (String, Int) -> Unit,
    onToggleControls: () -> Unit,
    onLoadPreviousAtEnd: () -> Unit,
    onTargetWidthChanged: (Int) -> Unit,
    jumpRequests: MutableSharedFlow<Pair<String, Int>>,
    volumeKeyEvents: MutableSharedFlow<Int>,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val containerSize = LocalWindowInfo.current.containerSize
    val screenWidthPx = containerSize.width.coerceAtLeast(360)
    val screenHeightPx = containerSize.height.coerceAtLeast(640)
    val effectiveTargetWidthPx = (screenWidthPx - with(density) { (sidePaddingDp * 2).dp.roundToPx() }).coerceAtLeast(360)
    LaunchedEffect(effectiveTargetWidthPx) { onTargetWidthChanged(effectiveTargetWidthPx) }

    // Build continuous multi-chapter vertical stream with minimalist dividers between chapters.
    val rowItems = remember(loadedChapters, streamPrevChapter, streamNextChapter, loadingNextChapter, nextChapterError) {
        buildList {
            add(WebtoonRowItem.StartBoundary(streamPrevChapter))
            loadedChapters.forEachIndexed { blockIdx, block ->
                if (blockIdx > 0) {
                    add(WebtoonRowItem.ChapterDivider(block.chapter))
                }
                for (page in block.pages) {
                    if (page.isReady && page.widthPx > 0 && page.heightPx > 0) {
                        val slices = MangaImageTiling.computeStripSlices(page.index, page.widthPx, page.heightPx)
                        slices.forEach { slice -> add(WebtoonRowItem.Slice(block.chapter.id, page, slice)) }
                    } else {
                        add(WebtoonRowItem.Placeholder(block.chapter.id, page))
                    }
                }
            }
            add(WebtoonRowItem.EndBoundary(streamNextChapter, loadingNextChapter, nextChapterError))
        }
    }

    val initialRowIndex = remember(streamGeneration) {
        val found = rowItems.indexOfFirst { item ->
            when (item) {
                is WebtoonRowItem.Slice -> item.chapterId == initialFocusChapterId && item.page.index == initialFocusPage
                is WebtoonRowItem.Placeholder -> item.chapterId == initialFocusChapterId && item.page.index == initialFocusPage
                else -> false
            }
        }
        if (found >= 0) found else 1.coerceAtMost(rowItems.lastIndex.coerceAtLeast(0))
    }

    val listState: LazyListState = remember(streamGeneration) {
        LazyListState(firstVisibleItemIndex = initialRowIndex)
    }

    // Mid-scroll pinch-to-zoom, 2D zoomed panning with inertial horizontal momentum, and strict tap/double-tap disambiguation.
    var zoom by remember(streamGeneration) { mutableFloatStateOf(1f) }
    var panX by remember(streamGeneration) { mutableFloatStateOf(0f) }
    val latestOnToggleControls by rememberUpdatedState(onToggleControls)
    val gestureHolder = remember(streamGeneration) { MangaGestureJobHolder() }
    val decaySpec = remember {
        exponentialDecay<Float>(
            frictionMultiplier = ReaderGestureConfig.COMPOSE_ZOOMED_FLING_FRICTION,
            absVelocityThreshold = 20f,
        )
    }
    DisposableEffect(gestureHolder) { onDispose { gestureHolder.cancelAll() } }

    val rowMeta = remember(rowItems, loadedChapters) {
        val pageCountByChapter = loadedChapters.associate { it.chapter.id to it.pages.size }
        val lastRowIdxByChapter = HashMap<String, Int>(loadedChapters.size)
        rowItems.forEachIndexed { idx, item ->
            when (item) {
                is WebtoonRowItem.Slice -> lastRowIdxByChapter[item.chapterId] = idx
                is WebtoonRowItem.Placeholder -> lastRowIdxByChapter[item.chapterId] = idx
                else -> Unit
            }
        }
        rowItems.mapIndexed { idx, item ->
            when (item) {
                is WebtoonRowItem.Slice -> WebtoonRowMeta(
                    chapterId = item.chapterId,
                    pageIndex = item.page.index,
                    chapterPageCount = pageCountByChapter[item.chapterId] ?: 0,
                    isLastRowOfChapter = lastRowIdxByChapter[item.chapterId] == idx,
                    isPageReady = item.page.isReady,
                )
                is WebtoonRowItem.Placeholder -> WebtoonRowMeta(
                    chapterId = item.chapterId,
                    pageIndex = item.page.index,
                    chapterPageCount = pageCountByChapter[item.chapterId] ?: 0,
                    isLastRowOfChapter = lastRowIdxByChapter[item.chapterId] == idx,
                    isPageReady = item.page.isReady,
                )
                is WebtoonRowItem.EndBoundary -> WebtoonRowMeta(isEndBoundary = true)
                is WebtoonRowItem.ChapterDivider -> WebtoonRowMeta(dividerNextChapterId = item.nextChapter.id)
                is WebtoonRowItem.StartBoundary -> WebtoonRowMeta()
            }
        }
    }
    val loadedChapterOrder = remember(loadedChapters) { loadedChapters.map { it.chapter.id } }

    var hasUserScrolled by remember(streamGeneration) { mutableStateOf(false) }
    LaunchedEffect(listState, streamGeneration) {
        snapshotFlow {
            listState.isScrollInProgress ||
                listState.firstVisibleItemScrollOffset > 0 ||
                listState.firstVisibleItemIndex != initialRowIndex
        }.collect { scrolled ->
            if (scrolled) hasUserScrolled = true
        }
    }

    val bottomTolerancePx = remember(density) { with(density) { 12.dp.roundToPx() } }

    LaunchedEffect(listState, rowMeta, loadedChapterOrder, streamNextChapter, loadingNextChapter, nextChapterError) {
        snapshotFlow {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo.map { VisibleWebtoonRow(it.index, it.offset, it.size) }
            evaluateWebtoonViewport(
                rows = rowMeta,
                loadedChapterOrder = loadedChapterOrder,
                visibleRows = visible,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                viewportStartOffset = info.viewportStartOffset,
                viewportEndOffset = info.viewportEndOffset,
                canScrollForward = listState.canScrollForward,
                hasUserScrolled = hasUserScrolled,
                hasMoreStreamChapters = streamNextChapter != null,
                loadingNextChapter = loadingNextChapter,
                hasNextChapterError = nextChapterError != null,
                bottomTolerancePx = bottomTolerancePx,
            )
        }
            .distinctUntilChanged()
            .collect { progress ->
                if (progress != null) {
                    onPageVisible(
                        progress.activeChapterId,
                        progress.activePageIndex,
                        progress.visiblePageRangeEnd,
                        progress.activeChapterId in progress.completedChapterIds,
                    )
                    progress.completedChapterIds.forEach(onChapterCompleted)
                    if (progress.shouldPreloadNext) {
                        onPreloadNext()
                    }
                }
            }
    }

    LaunchedEffect(jumpRequests, rowItems) {
        jumpRequests.collect { (targetChapterId, targetPage) ->
            val rowIdx = rowItems.indexOfFirst {
                when (it) {
                    is WebtoonRowItem.Slice -> it.chapterId == targetChapterId && it.page.index == targetPage
                    is WebtoonRowItem.Placeholder -> it.chapterId == targetChapterId && it.page.index == targetPage
                    else -> false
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
            .pointerInput(streamGeneration) {
                val tapClassifier = ReaderTapClassifier(
                    touchSlopPx = viewConfiguration.touchSlop,
                    doubleTapSlopPx = with(density) { ReaderGestureConfig.DOUBLE_TAP_SLOP_DP.dp.toPx() },
                )
                awaitEachGesture {
                    val downInitial = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val wasFlinging = listState.isScrollInProgress || gestureHolder.isActivelyFlinging()
                    gestureHolder.cancelFling()
                    if (tapClassifier.onDown(downInitial.position.x, downInitial.position.y, downInitial.uptimeMillis, wasFlinging)) {
                        gestureHolder.cancelPendingTap()
                    }

                    val downMain = awaitPointerEvent(PointerEventPass.Main)
                    if (downMain.changes.count { it.pressed } >= 2) {
                        gestureHolder.cancelPendingTap()
                        gestureHolder.cancelZoomAnim()
                        tapClassifier.onMultiTouch()
                    }

                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(downInitial.uptimeMillis, downInitial.position)
                    var horizontalPanUnlocked = false
                    var didHorizontalPan = false
                    var childConsumed = false
                    var gestureCancelled = false
                    var lastUpPos = downInitial.position
                    var lastUpTime = downInitial.uptimeMillis
                    var prevPinchSpan = 0f
                    var prevPinchCentroidX = 0f

                    while (true) {
                        val initialEvent = awaitPointerEvent(PointerEventPass.Initial)
                        val initialPressed = initialEvent.changes.filter { it.pressed }
                        if (initialPressed.size >= 2) {
                            if (!tapClassifier.isMultiTouch) {
                                gestureHolder.cancelPendingTap()
                                gestureHolder.cancelZoomAnim()
                                gestureHolder.cancelFling()
                                tapClassifier.onMultiTouch()
                            }
                            val p0 = initialPressed[0]
                            val p1 = initialPressed[1]
                            val currSpan = hypot(
                                (p0.position.x - p1.position.x).toDouble(),
                                (p0.position.y - p1.position.y).toDouble(),
                            ).toFloat()
                            val currCentroidX = (p0.position.x + p1.position.x) / 2f
                            if (prevPinchSpan > 1f && currSpan > 1f) {
                                val oldZoom = zoom
                                val nextZoom = (oldZoom * (currSpan / prevPinchSpan)).coerceIn(1f, 3.5f)
                                val maxPanX = ZoomPanMath.maxPan(size.width.toFloat(), size.width.toFloat(), nextZoom)
                                zoom = nextZoom
                                panX = if (nextZoom <= 1.01f) {
                                    0f
                                } else {
                                    ZoomPanMath.pinchTranslation(
                                        currentTranslation = panX,
                                        oldScale = oldZoom,
                                        newScale = nextZoom,
                                        previousCentroid = prevPinchCentroidX,
                                        currentCentroid = currCentroidX,
                                        viewportCenter = size.width / 2f,
                                    ).coerceIn(-maxPanX, maxPanX)
                                }
                            }
                            prevPinchSpan = currSpan
                            prevPinchCentroidX = currCentroidX
                            // Consume in Initial so LazyColumn never scrolls during a 2-finger pinch.
                            initialEvent.changes.forEach { it.consume() }
                        } else {
                            prevPinchSpan = 0f
                            if (tapClassifier.isMultiTouch && initialPressed.isNotEmpty()) {
                                // Keep residual finger movement after lifting one pinch finger from jerking LazyColumn.
                                initialEvent.changes.forEach { it.consume() }
                            }
                        }

                        val mainEvent = awaitPointerEvent(PointerEventPass.Main)
                        val mainPressed = mainEvent.changes.filter { it.pressed }

                        if (mainPressed.isEmpty()) {
                            if (mainEvent.type != PointerEventType.Release) gestureCancelled = true
                            val upChange = mainEvent.changes.firstOrNull { it.id == downInitial.id }
                                ?: mainEvent.changes.firstOrNull()
                            if (upChange != null) {
                                lastUpPos = upChange.position
                                lastUpTime = upChange.uptimeMillis
                                if (!tapClassifier.isMultiTouch) {
                                    velocityTracker.addPosition(upChange.uptimeMillis, upChange.position)
                                }
                                if (upChange.isConsumed) childConsumed = true
                            }
                            break
                        }

                        if (!tapClassifier.isMultiTouch && mainPressed.size == 1) {
                            val change = mainPressed[0]
                            if (change.isConsumed) {
                                childConsumed = true
                                gestureHolder.cancelPendingTap()
                                tapClassifier.onSuppress()
                            }
                            if (tapClassifier.onMove(change.position.x, change.position.y)) {
                                gestureHolder.cancelPendingTap()
                            }
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            if (zoom > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD) {
                                val dx = change.position.x - change.previousPosition.x
                                if (!horizontalPanUnlocked && abs(change.position.x - downInitial.position.x) > viewConfiguration.touchSlop * 0.75f) {
                                    horizontalPanUnlocked = true
                                }
                                if (horizontalPanUnlocked && dx != 0f) {
                                    val maxPanX = ZoomPanMath.maxPan(size.width.toFloat(), size.width.toFloat(), zoom)
                                    panX = (panX + dx).coerceIn(-maxPanX, maxPanX)
                                    didHorizontalPan = true
                                }
                            }
                        }
                    }

                    if (tapClassifier.isMultiTouch) {
                        tapClassifier.recordZoomEnd(lastUpTime)
                        if (zoom < ReaderGestureConfig.PINCH_SNAP_TO_FIT_THRESHOLD) {
                            zoom = 1f
                            panX = 0f
                        }
                    } else if (didHorizontalPan && zoom > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD && !gestureCancelled) {
                        tapClassifier.clearTapHistory()
                        val rawVel = velocityTracker.calculateVelocity()
                        val rawFlingVx = ZoomPanMath.computeAxisFlingVelocity(rawVel.x)
                        val w = size.width.toFloat()
                        val initialMaxPanX = ZoomPanMath.maxPan(w, w, zoom)
                        val flingVx = if ((panX <= -initialMaxPanX + 0.5f && rawFlingVx < 0f) || (panX >= initialMaxPanX - 0.5f && rawFlingVx > 0f)) {
                            0f
                        } else {
                            rawFlingVx
                        }
                        if (flingVx != 0f) {
                            gestureHolder.flingVx = flingVx
                            gestureHolder.flingVy = 0f
                            gestureHolder.flingJob = scope.launch {
                                try {
                                    AnimationState(initialValue = panX, initialVelocity = flingVx).animateDecay(decaySpec) {
                                        val maxPanX = ZoomPanMath.maxPan(w, w, zoom)
                                        val clamped = value.coerceIn(-maxPanX, maxPanX)
                                        panX = clamped
                                        gestureHolder.flingVx = velocity
                                        if (clamped != value) cancelAnimation()
                                    }
                                } finally {
                                    gestureHolder.flingVx = 0f
                                }
                            }
                        }
                    } else {
                        when (tapClassifier.onUp(lastUpPos.x, lastUpPos.y, lastUpTime, cancelled = gestureCancelled || childConsumed)) {
                            TapAction.DOUBLE_TAP -> {
                                gestureHolder.cancelPendingTap()
                                gestureHolder.cancelFling()
                                gestureHolder.cancelZoomAnim()
                                val animateZoom = ValueAnimator.areAnimatorsEnabled()
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                if (zoom > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD) {
                                    val startZoom = zoom
                                    val startPanX = panX
                                    gestureHolder.zoomAnimJob = scope.launch {
                                        if (animateZoom) {
                                            animate(0f, 1f, animationSpec = tween(210, easing = FastOutSlowInEasing)) { t, _ ->
                                                zoom = startZoom + (1f - startZoom) * t
                                                panX = startPanX * (1f - t)
                                            }
                                        }
                                        zoom = 1f
                                        panX = 0f
                                    }
                                } else {
                                    val targetZoom = 2.25f
                                    val maxPanX = ZoomPanMath.maxPan(w, w, targetZoom)
                                    val targetPanX = ZoomPanMath.doubleTapTranslation(lastUpPos.x, w / 2f, targetZoom, maxPanX)
                                    val verticalDelta = (lastUpPos.y - h / 2f) * (targetZoom - 1f) / targetZoom
                                    val startZoom = zoom
                                    val startPanX = panX
                                    gestureHolder.zoomAnimJob = scope.launch {
                                        if (animateZoom) {
                                            launch { listState.animateScrollBy(verticalDelta, tween(210, easing = FastOutSlowInEasing)) }
                                            animate(0f, 1f, animationSpec = tween(210, easing = FastOutSlowInEasing)) { t, _ ->
                                                zoom = startZoom + (targetZoom - startZoom) * t
                                                panX = startPanX + (targetPanX - startPanX) * t
                                            }
                                        } else {
                                            zoom = targetZoom
                                            panX = targetPanX
                                            listState.scrollBy(verticalDelta)
                                        }
                                    }
                                }
                            }
                            TapAction.PENDING_SINGLE_TAP -> {
                                gestureHolder.cancelPendingTap()
                                gestureHolder.pendingTapJob = scope.launch {
                                    delay(ReaderGestureConfig.DOUBLE_TAP_TIMEOUT_MS)
                                    tapClassifier.clearTapHistory()
                                    latestOnToggleControls()
                                }
                            }
                            TapAction.NONE -> Unit
                        }
                    }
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
            items(
                items = rowItems,
                key = { row ->
                    when (row) {
                        is WebtoonRowItem.StartBoundary -> "start-boundary"
                        is WebtoonRowItem.ChapterDivider -> "divider:${row.nextChapter.id}"
                        is WebtoonRowItem.Slice -> "slice:${row.chapterId}:${row.slice.key}"
                        is WebtoonRowItem.Placeholder -> "placeholder:${row.chapterId}:${row.page.index}"
                        is WebtoonRowItem.EndBoundary -> "end-boundary:${row.nextChapter?.id ?: "none"}"
                    }
                },
                contentType = { row ->
                    when (row) {
                        is WebtoonRowItem.StartBoundary -> "boundary"
                        is WebtoonRowItem.ChapterDivider -> "divider"
                        is WebtoonRowItem.Slice -> "slice"
                        is WebtoonRowItem.Placeholder -> "placeholder"
                        is WebtoonRowItem.EndBoundary -> "boundary"
                    }
                },
            ) { row ->
                when (row) {
                    is WebtoonRowItem.StartBoundary -> {
                        val prev = row.prevChapter
                        if (prev != null) {
                            val (title, subtitle) = formatChapterBoundary("Previous", prev)
                            MinimalChapterBoundary(
                                label = title,
                                subtitle = subtitle,
                                muted = false,
                                onClick = onLoadPreviousAtEnd,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            )
                        } else {
                            MinimalChapterBoundary(
                                label = "No previous chapter",
                                muted = true,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            )
                        }
                    }
                    is WebtoonRowItem.ChapterDivider -> {
                        val (title, subtitle) = formatChapterBoundary("Next", row.nextChapter)
                        MinimalChapterBoundary(
                            label = title,
                            subtitle = subtitle,
                            muted = false,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 44.dp),
                        )
                    }
                    is WebtoonRowItem.Slice -> {
                        WebtoonSliceTile(
                            chapterId = row.chapterId,
                            page = row.page,
                            slice = row.slice,
                            targetWidthPx = effectiveTargetWidthPx,
                            cropBorders = cropBorders,
                            bitmapCache = bitmapCache,
                        )
                    }
                    is WebtoonRowItem.Placeholder -> {
                        MangaPagePlaceholder(
                            page = row.page,
                            modifier = Modifier.fillMaxWidth().height(380.dp),
                            onRetry = { onRetryPage(row.chapterId, row.page.index) },
                        )
                    }
                    is WebtoonRowItem.EndBoundary -> {
                        val next = row.nextChapter
                        if (next != null) {
                            val (title, subtitle) = formatChapterBoundary("Next", next)
                            MinimalChapterBoundary(
                                label = title,
                                subtitle = subtitle,
                                muted = false,
                                loading = row.loading,
                                error = row.error,
                                onRetry = onPreloadNext,
                                onClick = if (!row.loading) onPreloadNext else null,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        } else {
                            MinimalChapterBoundary(
                                label = "No next chapter",
                                muted = true,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed interface WebtoonRowItem {
    data class StartBoundary(val prevChapter: MangaChapterEntity?) : WebtoonRowItem
    data class ChapterDivider(val nextChapter: MangaChapterEntity) : WebtoonRowItem
    data class Slice(val chapterId: String, val page: MangaPageEntry, val slice: ImageStripSlice) : WebtoonRowItem
    data class Placeholder(val chapterId: String, val page: MangaPageEntry) : WebtoonRowItem
    data class EndBoundary(
        val nextChapter: MangaChapterEntity?,
        val loading: Boolean,
        val error: String?,
    ) : WebtoonRowItem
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
    val cacheKey = MangaBitmapCache.sliceKey(chapterId, slice.key, targetWidthPx, cropBorders)
    var bitmap by remember(cacheKey) { mutableStateOf(bitmapCache.get(cacheKey)) }

    LaunchedEffect(cacheKey, file.path) {
        if (bitmap == null) {
            val decoded = bitmapCache.getOrDecode(cacheKey, Dispatchers.IO) {
                MangaImageTiling.decodeSliceBitmap(file, slice, targetWidthPx, cropBorders)
            }
            if (decoded != null) {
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

private sealed interface PagedSlot {
    data class StartBoundary(val prevChapter: MangaChapterEntity?) : PagedSlot
    data class ChapterDivider(val nextChapter: MangaChapterEntity) : PagedSlot
    data class Spread(
        val chapterId: String,
        val spread: DoublePageSpread,
        val pages: List<MangaPageEntry>,
    ) : PagedSlot
    data class EndBoundary(
        val nextChapter: MangaChapterEntity?,
        val loading: Boolean,
        val error: String?,
    ) : PagedSlot
}

@Composable
private fun PagedReaderCanvas(
    streamGeneration: Int,
    mode: MangaReaderMode,
    loadedChapters: List<LoadedChapterBlock>,
    initialFocusChapterId: String,
    initialFocusPage: Int,
    tapZones: Boolean,
    cropBorders: Boolean,
    bitmapCache: MangaBitmapCache,
    streamPrevChapter: MangaChapterEntity?,
    streamNextChapter: MangaChapterEntity?,
    loadingNextChapter: Boolean,
    nextChapterError: String?,
    onPageChanged: (String, Int, Int, Boolean?) -> Unit,
    onChapterCompleted: (String) -> Unit,
    onPreloadNext: () -> Unit,
    onRetryPage: (String, Int) -> Unit,
    onToggleControls: () -> Unit,
    onLoadPreviousAtEnd: () -> Unit,
    jumpRequests: MutableSharedFlow<Pair<String, Int>>,
    volumeKeyEvents: MutableSharedFlow<Int>,
) {
    val isRtl = mode == MangaReaderMode.PAGED_RTL || mode == MangaReaderMode.DOUBLE_PAGE
    val slots = remember(mode, loadedChapters, streamPrevChapter, streamNextChapter, loadingNextChapter, nextChapterError) {
        buildList {
            add(PagedSlot.StartBoundary(streamPrevChapter))
            loadedChapters.forEachIndexed { blockIdx, block ->
                if (blockIdx > 0) {
                    add(PagedSlot.ChapterDivider(block.chapter))
                }
                val spreads = if (mode == MangaReaderMode.DOUBLE_PAGE) {
                    MangaImageTiling.pairDoublePages(block.pages.map { it.widthPx to it.heightPx })
                } else {
                    block.pages.indices.map { DoublePageSpread(listOf(it)) }
                }
                spreads.forEach { spread ->
                    add(PagedSlot.Spread(block.chapter.id, spread, block.pages))
                }
            }
            add(PagedSlot.EndBoundary(streamNextChapter, loadingNextChapter, nextChapterError))
        }
    }

    key(streamGeneration, mode) {
        val initialSlot = remember {
            val found = slots.indexOfFirst { slot ->
                slot is PagedSlot.Spread && slot.chapterId == initialFocusChapterId && initialFocusPage in slot.spread.pageIndices
            }
            if (found >= 0) found else 1.coerceAtMost(slots.lastIndex.coerceAtLeast(0))
        }
        val pagerState: PagerState = rememberPagerState(initialPage = initialSlot) { slots.size }
        val scope = rememberCoroutineScope()

        val navigateForward: () -> Unit = {
            if (pagerState.currentPage < slots.lastIndex) {
                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
            } else if (streamNextChapter != null) {
                onPreloadNext()
            }
        }
        val navigateBackward: () -> Unit = {
            if (pagerState.currentPage > 0) {
                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
            } else if (streamPrevChapter != null) {
                onLoadPreviousAtEnd()
            }
        }

        LaunchedEffect(pagerState, slots, loadedChapters) {
            snapshotFlow { pagerState.currentPage }
                .distinctUntilChanged()
                .collect { slotIdx ->
                    when (val slot = slots.getOrNull(slotIdx)) {
                        is PagedSlot.Spread -> {
                            val maxPage = slot.spread.pageIndices.lastOrNull() ?: slot.spread.primaryPage
                            val reachedEnd = slot.pages.isNotEmpty() && maxPage >= slot.pages.lastIndex
                            onPageChanged(slot.chapterId, slot.spread.primaryPage, maxPage, reachedEnd)
                        }
                        is PagedSlot.ChapterDivider -> {
                            val nextIdx = loadedChapters.indexOfFirst { it.chapter.id == slot.nextChapter.id }
                            if (nextIdx > 0) {
                                onChapterCompleted(loadedChapters[nextIdx - 1].chapter.id)
                            }
                        }
                        is PagedSlot.EndBoundary -> {
                            loadedChapters.lastOrNull()?.chapter?.id?.let(onChapterCompleted)
                            if (slot.nextChapter != null && !slot.loading && slot.error == null) {
                                onPreloadNext()
                            }
                        }
                        else -> Unit
                    }
                }
        }

        LaunchedEffect(jumpRequests, slots) {
            jumpRequests.collect { (targetChapterId, targetPage) ->
                val slotIdx = slots.indexOfFirst {
                    it is PagedSlot.Spread && it.chapterId == targetChapterId && targetPage in it.spread.pageIndices
                }
                if (slotIdx >= 0 && slotIdx != pagerState.currentPage) {
                    pagerState.scrollToPage(slotIdx)
                }
            }
        }

        LaunchedEffect(volumeKeyEvents, pagerState, slots) {
            volumeKeyEvents.collect { code ->
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN) navigateForward() else navigateBackward()
            }
        }

        var zoomedSlotIndex by remember { mutableStateOf<Int?>(null) }
        val pageZoomed = zoomedSlotIndex == pagerState.currentPage

        LaunchedEffect(pagerState.currentPage) {
            if (zoomedSlotIndex != pagerState.currentPage) {
                zoomedSlotIndex = null
            }
        }

        HorizontalPager(
            state = pagerState,
            reverseLayout = isRtl,
            beyondViewportPageCount = 2,
            userScrollEnabled = !pageZoomed,
            key = { slotIdx ->
                when (val slot = slots[slotIdx]) {
                    is PagedSlot.StartBoundary -> "start-boundary"
                    is PagedSlot.ChapterDivider -> "divider:${slot.nextChapter.id}"
                    is PagedSlot.Spread -> "spread:${slot.chapterId}:${slot.spread.pageIndices.joinToString("-")}"
                    is PagedSlot.EndBoundary -> "end-boundary:${slot.nextChapter?.id ?: "none"}"
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { slotIdx ->
            when (val slot = slots[slotIdx]) {
                is PagedSlot.Spread -> {
                    val isCurrentSlot = slotIdx == pagerState.currentPage
                    val isSettledElsewhere = !pagerState.isScrollInProgress && pagerState.settledPage != slotIdx
                    ZoomableSpreadPage(
                        chapterId = slot.chapterId,
                        spread = slot.spread,
                        pages = slot.pages,
                        isRtl = isRtl,
                        tapZones = tapZones,
                        cropBorders = cropBorders,
                        bitmapCache = bitmapCache,
                        shouldResetZoom = isSettledElsewhere,
                        onZoomChanged = { zoomed ->
                            if (isCurrentSlot) {
                                zoomedSlotIndex = if (zoomed) slotIdx else null
                            } else if (!zoomed && zoomedSlotIndex == slotIdx) {
                                zoomedSlotIndex = null
                            }
                        },
                        onRetryPage = { pageIdx -> onRetryPage(slot.chapterId, pageIdx) },
                        onTapLeft = { if (isRtl) navigateForward() else navigateBackward() },
                        onTapRight = { if (isRtl) navigateBackward() else navigateForward() },
                        onTapCenter = onToggleControls,
                    )
                }
                is PagedSlot.StartBoundary -> {
                    val prev = slot.prevChapter
                    val (title, subtitle) = if (prev != null) formatChapterBoundary("Previous", prev) else ("No previous chapter" to null)
                    PagedBoundarySlot(
                        label = title,
                        subtitle = subtitle,
                        muted = prev == null,
                        tapZones = tapZones,
                        isRtl = isRtl,
                        onTapLeft = { if (isRtl) navigateForward() else if (prev != null) onLoadPreviousAtEnd() else navigateBackward() },
                        onTapRight = { if (isRtl) { if (prev != null) onLoadPreviousAtEnd() else navigateBackward() } else navigateForward() },
                        onTapCenter = if (prev != null) onLoadPreviousAtEnd else onToggleControls,
                    )
                }
                is PagedSlot.ChapterDivider -> {
                    val (title, subtitle) = formatChapterBoundary("Next", slot.nextChapter)
                    PagedBoundarySlot(
                        label = title,
                        subtitle = subtitle,
                        muted = false,
                        tapZones = tapZones,
                        isRtl = isRtl,
                        onTapLeft = { if (isRtl) navigateForward() else navigateBackward() },
                        onTapRight = { if (isRtl) navigateBackward() else navigateForward() },
                        onTapCenter = onToggleControls,
                    )
                }
                is PagedSlot.EndBoundary -> {
                    val next = slot.nextChapter
                    val (title, subtitle) = if (next != null) formatChapterBoundary("Next", next) else ("No next chapter" to null)
                    PagedBoundarySlot(
                        label = title,
                        subtitle = subtitle,
                        muted = next == null,
                        loading = slot.loading,
                        error = slot.error,
                        onRetry = if (next != null) onPreloadNext else null,
                        tapZones = tapZones,
                        isRtl = isRtl,
                        onTapLeft = { if (isRtl) navigateForward() else navigateBackward() },
                        onTapRight = { if (isRtl) navigateBackward() else navigateForward() },
                        onTapCenter = onToggleControls,
                    )
                }
            }
        }
    }
}

@Composable
private fun PagedBoundarySlot(
    label: String,
    subtitle: String? = null,
    muted: Boolean,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    tapZones: Boolean,
    isRtl: Boolean,
    onTapLeft: () -> Unit,
    onTapRight: () -> Unit,
    onTapCenter: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(tapZones, isRtl, label) {
                detectTapGestures(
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
            },
        contentAlignment = Alignment.Center,
    ) {
        MinimalChapterBoundary(
            label = label,
            subtitle = subtitle,
            muted = muted,
            loading = loading,
            error = error,
            onRetry = onRetry,
        )
    }
}

private class MangaGestureJobHolder {
    var pendingTapJob: Job? = null
    var zoomAnimJob: Job? = null
    var flingJob: Job? = null
    var flingVx: Float = 0f
    var flingVy: Float = 0f

    fun isActivelyFlinging(): Boolean =
        flingJob?.isActive == true &&
            hypot(flingVx.toDouble(), flingVy.toDouble()) > ReaderGestureConfig.FLING_STOP_VELOCITY_THRESHOLD_PX_S

    fun cancelPendingTap() {
        pendingTapJob?.cancel()
        pendingTapJob = null
    }

    fun cancelZoomAnim() {
        zoomAnimJob?.cancel()
        zoomAnimJob = null
    }

    fun cancelFling() {
        flingJob?.cancel()
        flingJob = null
        flingVx = 0f
        flingVy = 0f
    }

    fun cancelAll() {
        cancelPendingTap()
        cancelZoomAnim()
        cancelFling()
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
    shouldResetZoom: Boolean,
    onZoomChanged: (Boolean) -> Unit,
    onRetryPage: (Int) -> Unit,
    onTapLeft: () -> Unit,
    onTapRight: () -> Unit,
    onTapCenter: () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var scale by remember(chapterId, spread) { mutableFloatStateOf(1f) }
    var offsetX by remember(chapterId, spread) { mutableFloatStateOf(0f) }
    var offsetY by remember(chapterId, spread) { mutableFloatStateOf(0f) }

    val orderedIndices = if (isRtl && spread.pageIndices.size == 2) spread.pageIndices.asReversed() else spread.pageIndices
    val pageDimensions = orderedIndices.mapNotNull { idx -> pages.getOrNull(idx)?.let { it.widthPx to it.heightPx } }

    val latestTapZones by rememberUpdatedState(tapZones)
    val latestPageDimensions by rememberUpdatedState(pageDimensions)
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestOnTapLeft by rememberUpdatedState(onTapLeft)
    val latestOnTapRight by rememberUpdatedState(onTapRight)
    val latestOnTapCenter by rememberUpdatedState(onTapCenter)

    val gestureHolder = remember(chapterId, spread) { MangaGestureJobHolder() }
    val decaySpec = remember {
        exponentialDecay<Float>(
            frictionMultiplier = ReaderGestureConfig.COMPOSE_ZOOMED_FLING_FRICTION,
            absVelocityThreshold = 20f,
        )
    }

    val isZoomed = scale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD
    LaunchedEffect(isZoomed) { latestOnZoomChanged(isZoomed) }
    LaunchedEffect(shouldResetZoom) {
        if (shouldResetZoom && (scale > 1.001f || offsetX != 0f || offsetY != 0f)) {
            gestureHolder.cancelAll()
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            latestOnZoomChanged(false)
        }
    }
    DisposableEffect(gestureHolder) { onDispose { gestureHolder.cancelAll() } }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(chapterId, spread) {
                val tapClassifier = ReaderTapClassifier(
                    touchSlopPx = viewConfiguration.touchSlop,
                    doubleTapSlopPx = with(density) { ReaderGestureConfig.DOUBLE_TAP_SLOP_DP.dp.toPx() },
                )
                awaitEachGesture {
                    val downInitial = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val wasFlinging = gestureHolder.isActivelyFlinging()
                    gestureHolder.cancelFling()
                    if (tapClassifier.onDown(downInitial.position.x, downInitial.position.y, downInitial.uptimeMillis, wasFlinging)) {
                        gestureHolder.cancelPendingTap()
                    }

                    val downMain = awaitPointerEvent(PointerEventPass.Main)
                    if (downMain.changes.count { it.pressed } >= 2) {
                        gestureHolder.cancelPendingTap()
                        gestureHolder.cancelZoomAnim()
                        tapClassifier.onMultiTouch()
                    }

                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(downInitial.uptimeMillis, downInitial.position)
                    var didPanZoomed = false
                    var childConsumed = false
                    var gestureCancelled = false
                    var lastUpPos = downInitial.position
                    var lastUpTime = downInitial.uptimeMillis
                    var prevPinchSpan = 0f
                    var prevPinchCentroid = Offset.Zero

                    while (true) {
                        val initialEvent = awaitPointerEvent(PointerEventPass.Initial)
                        val initialPressed = initialEvent.changes.filter { it.pressed }
                        if (initialPressed.size >= 2) {
                            if (!tapClassifier.isMultiTouch) {
                                gestureHolder.cancelPendingTap()
                                gestureHolder.cancelZoomAnim()
                                gestureHolder.cancelFling()
                                tapClassifier.onMultiTouch()
                            }
                            val p0 = initialPressed[0]
                            val p1 = initialPressed[1]
                            val currSpan = hypot(
                                (p0.position.x - p1.position.x).toDouble(),
                                (p0.position.y - p1.position.y).toDouble(),
                            ).toFloat()
                            val currCentroid = Offset(
                                (p0.position.x + p1.position.x) / 2f,
                                (p0.position.y + p1.position.y) / 2f,
                            )
                            if (prevPinchSpan > 1f && currSpan > 1f) {
                                val oldScale = scale
                                val nextScale = (oldScale * (currSpan / prevPinchSpan)).coerceIn(1f, 4f)
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                val (cw, ch) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                val maxX = ZoomPanMath.maxPan(cw, w, nextScale)
                                val maxY = ZoomPanMath.maxPan(ch, h, nextScale)
                                scale = nextScale
                                if (nextScale <= 1.01f) {
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    offsetX = ZoomPanMath.pinchTranslation(
                                        currentTranslation = offsetX,
                                        oldScale = oldScale,
                                        newScale = nextScale,
                                        previousCentroid = prevPinchCentroid.x,
                                        currentCentroid = currCentroid.x,
                                        viewportCenter = w / 2f,
                                    ).coerceIn(-maxX, maxX)
                                    offsetY = ZoomPanMath.pinchTranslation(
                                        currentTranslation = offsetY,
                                        oldScale = oldScale,
                                        newScale = nextScale,
                                        previousCentroid = prevPinchCentroid.y,
                                        currentCentroid = currCentroid.y,
                                        viewportCenter = h / 2f,
                                    ).coerceIn(-maxY, maxY)
                                }
                                latestOnZoomChanged(nextScale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD)
                            }
                            prevPinchSpan = currSpan
                            prevPinchCentroid = currCentroid
                            // Consume in Initial so HorizontalPager never hijacks a 2-finger pinch.
                            initialEvent.changes.forEach { it.consume() }
                        } else {
                            prevPinchSpan = 0f
                            if (tapClassifier.isMultiTouch && initialPressed.isNotEmpty()) {
                                // Keep residual finger movement after lifting one pinch finger from turning pages.
                                initialEvent.changes.forEach { it.consume() }
                            }
                        }

                        val mainEvent = awaitPointerEvent(PointerEventPass.Main)
                        val mainPressed = mainEvent.changes.filter { it.pressed }

                        if (mainPressed.isEmpty()) {
                            if (mainEvent.type != PointerEventType.Release) gestureCancelled = true
                            val upChange = mainEvent.changes.firstOrNull { it.id == downInitial.id }
                                ?: mainEvent.changes.firstOrNull()
                            if (upChange != null) {
                                lastUpPos = upChange.position
                                lastUpTime = upChange.uptimeMillis
                                if (!tapClassifier.isMultiTouch) {
                                    velocityTracker.addPosition(upChange.uptimeMillis, upChange.position)
                                }
                                if (upChange.isConsumed) childConsumed = true
                            }
                            break
                        }

                        if (!tapClassifier.isMultiTouch && mainPressed.size == 1) {
                            val change = mainPressed[0]
                            if (change.isConsumed) {
                                childConsumed = true
                                gestureHolder.cancelPendingTap()
                                tapClassifier.onSuppress()
                            }
                            if (tapClassifier.onMove(change.position.x, change.position.y)) {
                                gestureHolder.cancelPendingTap()
                            }
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            if (scale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD && tapClassifier.isDragging) {
                                val dx = change.position.x - change.previousPosition.x
                                val dy = change.position.y - change.previousPosition.y
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                val (cw, ch) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                val maxX = ZoomPanMath.maxPan(cw, w, scale)
                                val maxY = ZoomPanMath.maxPan(ch, h, scale)
                                offsetX = (offsetX + dx).coerceIn(-maxX, maxX)
                                offsetY = (offsetY + dy).coerceIn(-maxY, maxY)
                                didPanZoomed = true
                                change.consume()
                            }
                        }
                    }

                    if (tapClassifier.isMultiTouch) {
                        tapClassifier.recordZoomEnd(lastUpTime)
                        if (scale < ReaderGestureConfig.PINCH_SNAP_TO_FIT_THRESHOLD) {
                            scale = 1f
                            offsetX = 0f
                            offsetY = 0f
                            latestOnZoomChanged(false)
                        }
                    } else if (didPanZoomed && scale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD && !gestureCancelled) {
                        tapClassifier.clearTapHistory()
                        val rawVel = velocityTracker.calculateVelocity()
                        val (rawFlingVx, rawFlingVy) = ZoomPanMath.computeFlingVelocity(rawVel.x, rawVel.y)
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val (initCw, initCh) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                        val initMaxX = ZoomPanMath.maxPan(initCw, w, scale)
                        val initMaxY = ZoomPanMath.maxPan(initCh, h, scale)
                        val flingVx = if ((offsetX <= -initMaxX + 0.5f && rawFlingVx < 0f) || (offsetX >= initMaxX - 0.5f && rawFlingVx > 0f)) 0f else rawFlingVx
                        val flingVy = if ((offsetY <= -initMaxY + 0.5f && rawFlingVy < 0f) || (offsetY >= initMaxY - 0.5f && rawFlingVy > 0f)) 0f else rawFlingVy
                        if (flingVx != 0f || flingVy != 0f) {
                            gestureHolder.flingVx = flingVx
                            gestureHolder.flingVy = flingVy
                            gestureHolder.flingJob = scope.launch {
                                if (flingVx != 0f) {
                                    launch {
                                        try {
                                            AnimationState(initialValue = offsetX, initialVelocity = flingVx).animateDecay(decaySpec) {
                                                val (cw, _) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                                val maxX = ZoomPanMath.maxPan(cw, w, scale)
                                                val clamped = value.coerceIn(-maxX, maxX)
                                                offsetX = clamped
                                                gestureHolder.flingVx = velocity
                                                if (clamped != value) cancelAnimation()
                                            }
                                        } finally {
                                            gestureHolder.flingVx = 0f
                                        }
                                    }
                                }
                                if (flingVy != 0f) {
                                    launch {
                                        try {
                                            AnimationState(initialValue = offsetY, initialVelocity = flingVy).animateDecay(decaySpec) {
                                                val (_, ch) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                                val maxY = ZoomPanMath.maxPan(ch, h, scale)
                                                val clamped = value.coerceIn(-maxY, maxY)
                                                offsetY = clamped
                                                gestureHolder.flingVy = velocity
                                                if (clamped != value) cancelAnimation()
                                            }
                                        } finally {
                                            gestureHolder.flingVy = 0f
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        when (tapClassifier.onUp(lastUpPos.x, lastUpPos.y, lastUpTime, cancelled = gestureCancelled || childConsumed)) {
                            TapAction.DOUBLE_TAP -> {
                                gestureHolder.cancelPendingTap()
                                gestureHolder.cancelFling()
                                gestureHolder.cancelZoomAnim()
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                val targetScale = if (scale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD) 1f else 2.25f
                                latestOnZoomChanged(targetScale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD)
                                val focusX = lastUpPos.x
                                val focusY = lastUpPos.y
                                val startScale = scale
                                val animateZoom = ValueAnimator.areAnimatorsEnabled()
                                gestureHolder.zoomAnimJob = scope.launch {
                                    if (animateZoom) {
                                        animate(
                                            initialValue = startScale,
                                            targetValue = targetScale,
                                            animationSpec = tween(210, easing = FastOutSlowInEasing),
                                        ) { nextScale, _ ->
                                            val prevScale = scale
                                            scale = nextScale
                                            if (nextScale <= 1.001f) {
                                                offsetX = 0f
                                                offsetY = 0f
                                            } else {
                                                val (cw, ch) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                                val maxX = ZoomPanMath.maxPan(cw, w, nextScale)
                                                val maxY = ZoomPanMath.maxPan(ch, h, nextScale)
                                                offsetX = ZoomPanMath.pinchTranslation(
                                                    currentTranslation = offsetX,
                                                    oldScale = prevScale,
                                                    newScale = nextScale,
                                                    previousCentroid = focusX,
                                                    currentCentroid = focusX,
                                                    viewportCenter = w / 2f,
                                                ).coerceIn(-maxX, maxX)
                                                offsetY = ZoomPanMath.pinchTranslation(
                                                    currentTranslation = offsetY,
                                                    oldScale = prevScale,
                                                    newScale = nextScale,
                                                    previousCentroid = focusY,
                                                    currentCentroid = focusY,
                                                    viewportCenter = h / 2f,
                                                ).coerceIn(-maxY, maxY)
                                            }
                                        }
                                    } else {
                                        scale = targetScale
                                        if (targetScale <= 1.001f) {
                                            offsetX = 0f
                                            offsetY = 0f
                                        } else {
                                            val (cw, ch) = ZoomPanMath.fittedContentSize(w, h, latestPageDimensions)
                                            val maxX = ZoomPanMath.maxPan(cw, w, targetScale)
                                            val maxY = ZoomPanMath.maxPan(ch, h, targetScale)
                                            offsetX = ZoomPanMath.doubleTapTranslation(focusX, w / 2f, targetScale, maxX)
                                            offsetY = ZoomPanMath.doubleTapTranslation(focusY, h / 2f, targetScale, maxY)
                                        }
                                    }
                                }
                            }
                            TapAction.PENDING_SINGLE_TAP -> {
                                gestureHolder.cancelPendingTap()
                                val tapX = lastUpPos.x
                                val viewportW = size.width.coerceAtLeast(1)
                                gestureHolder.pendingTapJob = scope.launch {
                                    delay(ReaderGestureConfig.DOUBLE_TAP_TIMEOUT_MS)
                                    tapClassifier.clearTapHistory()
                                    if (!latestTapZones || scale > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD) {
                                        latestOnTapCenter()
                                    } else {
                                        val fracX = tapX / viewportW.toFloat()
                                        when {
                                            fracX < 0.28f -> latestOnTapLeft()
                                            fracX > 0.72f -> latestOnTapRight()
                                            else -> latestOnTapCenter()
                                        }
                                    }
                                }
                            }
                            TapAction.NONE -> Unit
                        }
                    }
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
                    translationX = offsetX
                    translationY = offsetY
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
    val cacheKey = MangaBitmapCache.pageKey(chapterId, page.index, cropBorders)
    var bitmap by remember(cacheKey) { mutableStateOf(bitmapCache.get(cacheKey)) }

    LaunchedEffect(cacheKey, file.path) {
        if (bitmap == null) {
            val decoded = bitmapCache.getOrDecode(cacheKey, Dispatchers.IO) {
                MangaImageTiling.decodePageBitmap(
                    file = file,
                    maxSidePx = 2400,
                    cropBorders = cropBorders,
                    knownWidthPx = page.widthPx,
                    knownHeightPx = page.heightPx,
                )
            }
            if (decoded != null) {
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

internal fun formatChapterBoundary(prefix: String, chapter: MangaChapterEntity): Pair<String, String?> {
    val numLabel = formatChapterNumber(chapter.chapterNumber)
    if (numLabel.isBlank()) {
        return "$prefix · ${chapter.name}" to null
    }
    val numToken = Regex.escape(numLabel.removePrefix("Ch. ").trim())
    val stripped = chapter.name.trim()
        .replace(Regex("""^(?i)(?:ch(?:apter)?\.?\s*)?$numToken(?:\s*[:\-–—·]\s*|\s+)?"""), "")
        .trim()
    return "$prefix · $numLabel" to stripped.ifBlank { null }
}

@Composable
private fun MinimalChapterBoundary(
    label: String,
    subtitle: String? = null,
    muted: Boolean = false,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .width(32.dp)
                .height(1.dp)
                .background(Ink.Line.copy(alpha = .7f)),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            label,
            color = if (muted) Ink.Muted else Ink.Text.copy(alpha = .88f),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Muted, strokeWidth = 1.6.dp)
        } else if (error != null && onRetry != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Text("Retry", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .width(32.dp)
                .height(1.dp)
                .background(Ink.Line.copy(alpha = .7f)),
        )
    }
}

@Composable
private fun MangaChapterPickerSheet(
    chapters: List<MangaChapterEntity>,
    currentChapterId: String?,
    onSelect: (MangaChapterEntity) -> Unit,
    dismiss: () -> Unit,
) {
    val currentIdx = remember(chapters, currentChapterId) {
        chapters.indexOfFirst { it.id == currentChapterId }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentIdx - 2).coerceIn(0, (chapters.lastIndex).coerceAtLeast(0)),
    )
    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Chapters", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            LazyColumn(state = listState, modifier = Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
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
            MangaReaderModePicker(mode, onMode)

            Spacer(Modifier.height(18.dp))
            Text("Background", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            val bgRows = remember { MangaBackground.entries.chunked(2) }
            Column(
                Modifier.fillMaxWidth().background(Ink.Raised, RoundedCornerShape(12.dp)).padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                bgRows.forEach { rowBgs ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowBgs.forEach { bg ->
                            val active = bg == prefs.mangaReaderBackground
                            Surface(
                                onClick = { onBackground(bg) },
                                modifier = Modifier.weight(1f).heightIn(min = 42.dp).semantics { selected = active },
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) Ink.Accent.copy(alpha = .15f) else Ink.Raised,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(bg.label, color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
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
            ReaderSettingsSwitchRow("Tap zones", "Tap left/right edges to turn pages", prefs.mangaTapZones, onTapZones)
            ReaderSettingsSwitchRow("Crop borders", "Trim solid white or black edges", prefs.mangaCropBorders, onCropBorders)
            ReaderSettingsSwitchRow("Double-page in landscape", "Auto-pair pages side-by-side on wide screens", prefs.mangaDoublePageLandscape, onDoublePageLandscape)
            ReaderSettingsSwitchRow("Keep screen awake", "Prevent display sleep while reading", prefs.keepAwake, onKeepAwake)
            ReaderSettingsSwitchRow("Incognito mode", "Pause history & progress sync", prefs.mangaIncognito, onIncognito)
        }
    }
}
