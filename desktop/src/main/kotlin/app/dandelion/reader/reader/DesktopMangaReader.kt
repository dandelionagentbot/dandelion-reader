package app.dandelion.reader.reader

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.LocalAppPalette
import app.dandelion.reader.ui.ResizablePanelDivider
import app.dandelion.reader.ui.Symbols
import app.dandelion.reader.ui.mangaBackgroundColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.LinkedHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class MangaLeftTab(val label: String) {
    CHAPTERS("Chapters"),
    DISPLAY("Display"),
}

private data class MangaPage(
    val index: Int,
    val file: File? = null,
    val width: Int = 1000,
    val height: Int = 1400,
    val failed: Boolean = false,
    val refresh: Boolean = false,
) {
    val slices = DesktopTilingMath.computeStripSlices(index, width, height)
    val longStrip get() = height > width * 3L
}

/**
 * Bounded per-chapter bitmap LRU cache (64 MB) that decodes each tall Webtoon strip file once
 * for neighboring slices, caps concurrent decodes to prevent native memory spikes, and serves
 * instant cache hits during scrolling and page turns.
 */
internal class DesktopMangaBitmapCache(
    private val maxBytes: Long = 64L * 1024L * 1024L,
) {
    private data class SliceKey(val pageIndex: Int, val sliceIndex: Int, val fileStamp: Long)

    private val lock = Any()
    private var currentBytes = 0L
    private val lru = LinkedHashMap<SliceKey, Pair<ImageBitmap, Long>>(24, 0.75f, true)
    private val pageLocks = Array(16) { Mutex() }
    private val decodePermits = Semaphore(2)

    internal val cachedBytes: Long get() = synchronized(lock) { currentBytes }
    internal val cachedCount: Int get() = synchronized(lock) { lru.size }

    private fun keyFor(pageIndex: Int, file: File, slice: ImageStripSlice?): SliceKey =
        SliceKey(pageIndex, slice?.sliceIndex ?: -1, file.lastModified() xor file.length())

    fun peek(pageIndex: Int, file: File?, slice: ImageStripSlice?): ImageBitmap? {
        val f = file ?: return null
        val key = keyFor(pageIndex, f, slice)
        return synchronized(lock) { lru[key]?.first }
    }

    private fun put(key: SliceKey, bmp: ImageBitmap) {
        val bytes = bmp.width.toLong() * bmp.height.toLong() * 4L
        var evicted = 0L
        synchronized(lock) {
            lru.put(key, bmp to bytes)?.let { old ->
                currentBytes -= old.second
                evicted += old.second
            }
            currentBytes += bytes
            while (currentBytes > maxBytes && lru.size > 1) {
                val eldest = lru.keys.first()
                val removed = lru.remove(eldest)!!
                currentBytes -= removed.second
                evicted += removed.second
            }
        }
        NativeBitmapReclaimer.onEvicted(evicted)
    }

    suspend fun load(
        pageIndex: Int,
        file: File,
        slice: ImageStripSlice?,
        allSlices: List<ImageStripSlice>,
    ): ImageBitmap? {
        val key = keyFor(pageIndex, file, slice)
        synchronized(lock) { lru[key]?.let { return it.first } }
        return withContext(Dispatchers.IO) {
            pageLocks[pageIndex.mod(pageLocks.size)].withLock {
                synchronized(lock) { lru[key]?.let { return@withContext it.first } }
                currentCoroutineContext().ensureActive()
                decodePermits.withPermit {
                    runCatching {
                        file.openImage().use { img ->
                            if (slice == null) {
                                val bmp = img.decodeRows(0, img.height, maxWidth = MAX_MANGA_DECODE_WIDTH)
                                put(key, bmp)
                                bmp
                            } else {
                                // Decode the requested slice plus immediate adjacent slices from the
                                // same open Skia Image so long Webtoon strips are never decoded once per slice.
                                val target = img.decodeRows(slice.topPx, slice.sliceHeightPx, maxWidth = MAX_MANGA_DECODE_WIDTH)
                                put(key, target)
                                val neighbors = listOf(slice.sliceIndex + 1, slice.sliceIndex - 1)
                                for (nIdx in neighbors) {
                                    val neighbor = allSlices.getOrNull(nIdx) ?: continue
                                    val nKey = keyFor(pageIndex, file, neighbor)
                                    val already = synchronized(lock) { lru.containsKey(nKey) }
                                    if (!already) {
                                        currentCoroutineContext().ensureActive()
                                        val nBmp = img.decodeRows(neighbor.topPx, neighbor.sliceHeightPx, maxWidth = MAX_MANGA_DECODE_WIDTH)
                                        put(nKey, nBmp)
                                    }
                                }
                                target
                            }
                        }
                    }.getOrNull()
                }
            }
        }
    }

    fun clear() {
        val released: Long
        synchronized(lock) {
            released = currentBytes
            lru.clear()
            currentBytes = 0L
        }
        NativeBitmapReclaimer.onEvicted(released)
    }

    companion object {
        internal const val MAX_MANGA_DECODE_WIDTH = 2560
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopMangaReader(
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    initialChapter: MangaChapterEntity,
    preferences: DesktopAppPreferences,
    loadPages: suspend (MangaChapterEntity) -> Result<DesktopChapterPages>,
    shelfNames: List<String>,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onUpdateChapterProgress: (MangaChapterEntity, Boolean?, Int?) -> Unit,
    onRecordSession: (ReadingSessionEntity) -> Unit,
    onToggleFullscreen: () -> Unit,
    onClose: () -> Unit,
    initialPanelOpen: Boolean = false,
    initialLeftTab: MangaLeftTab = MangaLeftTab.CHAPTERS,
) {
    val palette = LocalAppPalette.current
    val focusRequester = remember { FocusRequester() }
    val orderedChapters = remember(chapters) { sortMangaChaptersAscending(chapters) }

    var activeChapter by remember(initialChapter.id) { mutableStateOf(initialChapter) }
    var source by remember(activeChapter.id) { mutableStateOf<DesktopChapterPages?>(null) }
    val pages = remember(activeChapter.id) { mutableStateListOf<MangaPage>() }
    val bitmapCache = remember(activeChapter.id) { DesktopMangaBitmapCache() }
    var retry by remember(activeChapter.id) { mutableStateOf(0) }
    val shown = remember(activeChapter.id) { mutableStateMapOf<Int, Boolean>() }
    var loading by remember(activeChapter.id) { mutableStateOf(true) }
    var loadError by remember(activeChapter.id) { mutableStateOf<String?>(null) }

    DisposableEffect(activeChapter.id) {
        onDispose { bitmapCache.clear() }
    }

    var mode by remember(series.id, shelfNames) { mutableStateOf(series.readerModeOverride ?: defaultMangaReaderModeForShelves(shelfNames, preferences.mangaReaderMode)) }
    var background by remember { mutableStateOf(preferences.mangaReaderBackground) }
    var sidePadding by remember { mutableStateOf(preferences.mangaWebtoonSidePadding) }
    var dimming by remember { mutableStateOf(preferences.mangaDimming) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var doublePageRtl by remember { mutableStateOf(preferences.mangaDoublePageRtl) }
    var incognito by remember { mutableStateOf(preferences.mangaIncognito) }
    var preloadPages by remember { mutableStateOf(preferences.mangaPreloadPages) }
    var progressBarPosition by remember { mutableStateOf(preferences.readerProgressBarPosition) }
    var zoomPreset by remember { mutableStateOf(ReaderZoomPreset.ACTUAL_100) }
    var customZoom by remember { mutableStateOf(1f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var currentPage by remember(activeChapter.id) { mutableStateOf(activeChapter.lastPageRead.coerceAtLeast(0)) }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_200L)
            toastMessage = null
        }
    }

    var leftPanelOpen by remember { mutableStateOf(initialPanelOpen) }
    var leftTab by remember { mutableStateOf(initialLeftTab) }

    val sessionStartMs = remember(series.id) { System.currentTimeMillis() }
    val visitedPages = remember(series.id) { mutableSetOf<Pair<String, Int>>() }
    val lastVisited by rememberUpdatedState(currentPage)

    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    DisposableEffect(preferences.keepAwake) {
        WindowsPlatform.setKeepAwake(preferences.keepAwake)
        onDispose { WindowsPlatform.setKeepAwake(false) }
    }

    LaunchedEffect(activeChapter.id, retry) {
        if (source != null) return@LaunchedEffect
        loading = true
        loadError = null
        loadPages(activeChapter).onSuccess { files ->
            pages.addAll(List(files.count) { MangaPage(it) })
            source = files
            currentPage = activeChapter.lastPageRead.coerceIn(0, pages.lastIndex)
            loading = false
        }.onFailure {
            loadError = it.message ?: tr("Unable to load chapter pages.", "No se han podido cargar las páginas del capítulo.")
            loading = false
        }
    }

    // Fetch the resumed page first. A slow or damaged later page must not block reading.
    val files = source
    val requestedPage = currentPage
    LaunchedEffect(files, requestedPage, retry, preferences.mangaPreloadPages) {
        if (files == null) return@LaunchedEffect
        val indices = pages.filter { it.refresh }.map { it.index } + listOf(requestedPage, requestedPage + 1, requestedPage - 1) +
            (2..preferences.mangaPreloadPages).map { requestedPage + it }
        for (idx in indices) {
            if (idx !in pages.indices || pages[idx].file != null || pages[idx].failed) continue
            val refresh = pages[idx].refresh
            pages[idx] = try {
                withContext(Dispatchers.IO) {
                    val file = files.fileAt(idx, refresh)
                    file.openImage().use { MangaPage(idx, file, it.width, it.height) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                MangaPage(idx, failed = true)
            }
        }
    }

    fun retryPage(index: Int) {
        pages[index] = MangaPage(index, refresh = true)
        retry++
    }

    DisposableEffect(series.id) {
        onDispose {
            val now = System.currentTimeMillis()
            val dur = now - sessionStartMs
            if (dur >= 5_000L && visitedPages.isNotEmpty() && !preferences.mangaIncognito) {
                onRecordSession(
                    ReadingSessionEntity(
                        bookId = series.id,
                        bookTitle = series.title,
                        startedAt = sessionStartMs,
                        endedAt = now,
                        durationMs = dur,
                        pagesRead = visitedPages.size,
                        startPage = visitedPages.first().second,
                        endPage = lastVisited,
                        dayKey = localDayKey(now),
                    ),
                )
            }
        }
    }

    // Keep geometry and subcomposed page content on the same snapshot during asynchronous loads.
    val layoutPages = pages.toList()
    val spreads = remember(layoutPages, mode) {
        if (mode == MangaReaderMode.DOUBLE_PAGE) {
            DesktopTilingMath.pairDoublePages(layoutPages.map { it.width to it.height })
        } else {
            layoutPages.indices.map { DoublePageSpread(listOf(it)) }
        }
    }
    val currentSlot = remember(spreads, currentPage) {
        spreads.indexOfFirst { currentPage in it.pageIndices }.coerceAtLeast(0)
    }
    val visiblePages = spreads.getOrNull(currentSlot)?.pageIndices.orEmpty()
    val hasLongStrip = visiblePages.any { layoutPages[it].longStrip }

    // Pre-decode the immediate next page/spread already on disk into the bounded LRU cache
    // so flipping pages in paged/double-page/webtoon mode is instantaneous.
    LaunchedEffect(bitmapCache, currentSlot, spreads, layoutPages, mode) {
        if (layoutPages.isEmpty()) return@LaunchedEffect
        delay(50L)
        val candidateIndices = buildList {
            spreads.getOrNull(currentSlot + 1)?.pageIndices?.let(::addAll)
            spreads.getOrNull(currentSlot - 1)?.pageIndices?.let(::addAll)
        }.distinct()
        for (pIdx in candidateIndices) {
            val p = layoutPages.getOrNull(pIdx) ?: continue
            val f = p.file ?: continue
            val firstSlice = if (mode == MangaReaderMode.WEBTOON || p.longStrip) p.slices.firstOrNull() else null
            if (bitmapCache.peek(p.index, f, firstSlice) == null) {
                bitmapCache.load(p.index, f, firstSlice, p.slices)
            }
        }
    }
    val rendered = visiblePages.isNotEmpty() && visiblePages.all { shown[it] == true }
    LaunchedEffect(activeChapter.id, visiblePages, rendered) {
        if (rendered && !preferences.mangaIncognito) {
            visiblePages.forEach { visitedPages.add(activeChapter.id to it) }
            val last = visiblePages.last()
            onUpdateChapterProgress(activeChapter, if (last == pages.lastIndex) true else null, last)
        }
    }
    val chapterIdx = orderedChapters.indexOfFirst { it.id == activeChapter.id }
    val prevChapter = orderedChapters.getOrNull(chapterIdx - 1)
    val nextChapter = orderedChapters.getOrNull(chapterIdx + 1)
    val isRtl = mode == MangaReaderMode.PAGED_RTL || (mode == MangaReaderMode.DOUBLE_PAGE && doublePageRtl)
    var scrollTarget by remember(activeChapter.id) { mutableStateOf<Int?>(null) }

    fun goTo(index: Int) {
        if (mode == MangaReaderMode.WEBTOON) scrollTarget = index else currentPage = index
    }

    fun stepPage(delta: Int) {
        if (pages.isEmpty()) return
        if (mode == MangaReaderMode.DOUBLE_PAGE && spreads.isNotEmpty()) {
            val next = currentSlot + delta
            if (next < 0 && prevChapter != null) {
                activeChapter = prevChapter
            } else if (next > spreads.lastIndex && nextChapter != null) {
                activeChapter = nextChapter
            } else {
                currentPage = spreads[next.coerceIn(0, spreads.lastIndex)].primaryPage
            }
        } else {
            val next = currentPage + delta
            if (next < 0 && prevChapter != null) {
                activeChapter = prevChapter
            } else if (next > pages.lastIndex && nextChapter != null) {
                activeChapter = nextChapter
            } else {
                goTo(next.coerceIn(0, pages.lastIndex))
            }
        }
    }

    val bg = mangaBackgroundColor(background, palette)
    val density = LocalDensity.current
    val canvasWDp = with(density) { canvasSize.width.toDp().value }.coerceAtLeast(160f)
    val canvasHDp = with(density) { canvasSize.height.toDp().value }.coerceAtLeast(160f)
    val mangaTopPadDp = if (progressBarPosition == ReaderProgressBarPosition.TOP) 72f else 16f
    val mangaBotPadDp = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 78f else 16f
    val mangaStartPadDp = if (progressBarPosition == ReaderProgressBarPosition.LEFT) 64f else 24f
    val mangaEndPadDp = if (progressBarPosition == ReaderProgressBarPosition.RIGHT) 64f else 24f

    fun fitZoomFor(preset: ReaderZoomPreset): Float {
        if (preset == ReaderZoomPreset.ACTUAL_100) return 1f
        if (preset == ReaderZoomPreset.CUSTOM) return customZoom
        if (layoutPages.isEmpty() || canvasSize.width <= 0 || canvasSize.height <= 0) return 1f
        return if (mode == MangaReaderMode.WEBTOON) {
            val effSidePad = min(sidePadding.toFloat(), canvasWDp * 0.4f)
            val baseW = (canvasWDp - effSidePad * 2f).coerceAtLeast(120f)
            val curPage = layoutPages.getOrNull(currentPage)
            val aspect = if (curPage != null && curPage.width > 0 && curPage.height > 0) {
                curPage.width.toFloat() / curPage.height.toFloat()
            } else 0.7f
            val baseH = baseW / aspect.coerceAtLeast(0.1f)
            computeFitZoom(preset, canvasWDp, canvasHDp, baseW, baseH, maxZoom = 5.0f)
        } else {
            val spread = spreads.getOrNull(currentSlot) ?: DoublePageSpread(listOf(currentPage))
            val comfortW = (canvasWDp - mangaStartPadDp - mangaEndPadDp).coerceAtLeast(160f)
            val comfortH = (canvasHDp - mangaTopPadDp - mangaBotPadDp).coerceAtLeast(160f)
            val gapW = if (spread.pageIndices.size == 2) 8f else 0f
            val perW = if (spread.pageIndices.size == 2) (comfortW - gapW).coerceAtLeast(2f) / 2f else comfortW
            var sumBaseW = 0f
            var maxBaseH = 0f
            for (pIdx in spread.pageIndices) {
                val p = layoutPages.getOrNull(pIdx) ?: continue
                val aspect = p.width.toFloat() / p.height.coerceAtLeast(1)
                val bH = min(comfortH, perW / aspect)
                sumBaseW += bH * aspect
                maxBaseH = max(maxBaseH, bH)
            }
            if (sumBaseW <= 0f || maxBaseH <= 0f) 1f
            else computeFitZoom(preset, canvasWDp, canvasHDp, sumBaseW, maxBaseH, fixedGapW = gapW, maxZoom = 5.0f)
        }
    }

    val effectiveZoom = when (zoomPreset) {
        ReaderZoomPreset.ACTUAL_100 -> 1f
        ReaderZoomPreset.FIT_WIDTH -> fitZoomFor(ReaderZoomPreset.FIT_WIDTH)
        ReaderZoomPreset.FIT_HEIGHT -> fitZoomFor(ReaderZoomPreset.FIT_HEIGHT)
        ReaderZoomPreset.CUSTOM -> customZoom
    }

    fun setCustomZoom(target: Float) {
        customZoom = target.coerceIn(0.25f, 5.0f)
        zoomPreset = ReaderZoomPreset.CUSTOM
    }

    fun cycleZoomPreset() {
        val next = nextZoomPreset(zoomPreset)
        zoomPreset = next
        val nextZoom = fitZoomFor(next)
        if (next == ReaderZoomPreset.ACTUAL_100) customZoom = 1f
        toastMessage = next.toastLabel(nextZoom)
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    ev.key == Key.Escape -> { onClose(); true }
                    ev.key == Key.F11 -> { onToggleFullscreen(); true }
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> { setCustomZoom(effectiveZoom + 0.15f); true }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> { setCustomZoom(effectiveZoom - 0.15f); true }
                    ev.isCtrlPressed && ev.key == Key.Zero -> { zoomPreset = ReaderZoomPreset.ACTUAL_100; customZoom = 1f; true }
                    ev.key == Key.PageDown || ev.key == Key.Spacebar -> { stepPage(1); true }
                    ev.key == Key.PageUp -> { stepPage(-1); true }
                    ev.key == Key.DirectionRight -> {
                        stepPage(if (isRtl) -1 else 1); true
                    }
                    ev.key == Key.DirectionLeft -> {
                        stepPage(if (isRtl) 1 else -1); true
                    }
                    else -> false
                }
            },
    ) {
        // Left Reader Tool Strip
        Surface(color = Ink.Surface, modifier = Modifier.width(56.dp).fillMaxHeight()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ReaderRailIconButton(Symbols.Back, t("Back (Esc)", "Volver (Esc)"), onClick = onClose)
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                ReaderRailIconButton(
                    icon = Symbols.Toc,
                    tooltip = t("Chapters", "Capítulos"),
                    active = leftPanelOpen && leftTab == MangaLeftTab.CHAPTERS,
                    onClick = {
                        if (leftPanelOpen && leftTab == MangaLeftTab.CHAPTERS) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = MangaLeftTab.CHAPTERS }
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Settings,
                    tooltip = t("Manga Reader Display", "Visualización del lector de manga"),
                    active = leftPanelOpen && leftTab == MangaLeftTab.DISPLAY,
                    onClick = {
                        if (leftPanelOpen && leftTab == MangaLeftTab.DISPLAY) leftPanelOpen = false
                        else { leftPanelOpen = true; leftTab = MangaLeftTab.DISPLAY }
                    },
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Ink.Line)
                val modeIcon = when (mode) {
                    MangaReaderMode.WEBTOON -> Symbols.Webtoon
                    MangaReaderMode.DOUBLE_PAGE -> Symbols.DoublePage
                    else -> Symbols.Book
                }
                ReaderRailIconButton(
                    icon = modeIcon,
                    tooltip = t("Mode: ${mode.localizedLabel()}", "Modo: ${mode.localizedLabel()}"),
                    onClick = {
                        val all = MangaReaderMode.entries
                        mode = all[(all.indexOf(mode) + 1) % all.size]
                        onUpdatePreferences { it.copy(mangaReaderMode = mode) }
                    },
                )
                ReaderRailIconButton(
                    icon = Symbols.Contrast,
                    tooltip = t("Background: ${background.localizedLabel()}", "Fondo: ${background.localizedLabel()}"),
                    onClick = {
                        val all = MangaBackground.entries
                        background = all[(all.indexOf(background) + 1) % all.size]
                        onUpdatePreferences { it.copy(mangaReaderBackground = background) }
                    },
                )
                Spacer(Modifier.weight(1f))
                ReaderRailZoomControls(
                    zoom = effectiveZoom,
                    preset = zoomPreset,
                    onCyclePreset = ::cycleZoomPreset,
                    onZoomIn = { setCustomZoom(effectiveZoom + 0.15f) },
                    onZoomOut = { setCustomZoom(effectiveZoom - 0.15f) },
                )
            }
        }
        VerticalDivider(color = Ink.Line)

        // Docked Left Panel (resizable)
        if (leftPanelOpen) {
            var leftPanelWidthDp by remember(preferences.readerPanelWidthDp) {
                mutableStateOf(preferences.effectiveReaderPanelWidthDp.toFloat())
            }
            Surface(color = Ink.Background, modifier = Modifier.width(leftPanelWidthDp.dp).fillMaxHeight()) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val tabTitle = if (leftTab == MangaLeftTab.DISPLAY) t("Display", "Vista") else t("Chapters", "Capítulos")
                            Text("$tabTitle · ${activeChapter.name}", style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { leftPanelOpen = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (leftTab != MangaLeftTab.DISPLAY) {
                        HorizontalDivider(color = Ink.Line)
                        Spacer(Modifier.height(10.dp))
                    }
                    when (leftTab) {
                        MangaLeftTab.CHAPTERS -> {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(orderedChapters.asReversed()) { ch ->
                                    val active = ch.id == activeChapter.id
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) Ink.Raised else Color.Transparent)
                                            .clickable { activeChapter = ch }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            ch.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (active) Ink.Accent else if (ch.isRead) Ink.Muted else Ink.Text,
                                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (ch.isDownloaded) {
                                            Icon(Symbols.Downloaded, null, tint = Ink.Accent, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                        }

                        MangaLeftTab.DISPLAY -> {
                            var displaySubTab by remember(series.id) { mutableStateOf("display") }
                            Column(modifier = Modifier.fillMaxSize()) {
                                ReaderQuickUnderlineTabs(
                                    tabs = listOf(
                                        "display" to t("Display", "Vista"),
                                        "controls" to t("Controls", "Controles"),
                                    ),
                                    selectedKey = displaySubTab,
                                    onSelect = { displaySubTab = it },
                                )
                                Spacer(Modifier.height(14.dp))
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                ) {
                                    if (displaySubTab == "display") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ReaderSettingsSectionHeader(t("Reading mode", "Modo de lectura"))
                                            MangaReaderModeSegmentedGrid(
                                                selected = mode,
                                                onSelect = { m ->
                                                    mode = m
                                                    onUpdatePreferences { it.copy(mangaReaderMode = m) }
                                                },
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            ReaderSettingsSectionHeader(t("Background", "Fondo"))
                                            MangaBackgroundSegmentedGrid(
                                                selected = background,
                                                onSelect = { b ->
                                                    background = b
                                                    onUpdatePreferences { it.copy(mangaReaderBackground = b) }
                                                },
                                            )
                                            ReaderDimmingControlRow(
                                                dimming = dimming,
                                                onDimmingChange = {
                                                    dimming = it
                                                    onUpdatePreferences { p -> p.copy(mangaDimming = dimming) }
                                                },
                                            )
                                        }

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            ReaderSettingsSectionHeader(t("Comfort", "Lectura"))
                                            Spacer(Modifier.height(4.dp))
                                            if (mode == MangaReaderMode.WEBTOON) {
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                        Text(t("Webtoon side padding", "Margen lateral de webtoon"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                                        Text("${sidePadding}dp", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = Ink.Accent)
                                                    }
                                                    ReaderSlimSlider(
                                                        value = sidePadding.toFloat(),
                                                        valueRange = 0f..360f,
                                                        onValueChange = {
                                                            sidePadding = it.roundToInt()
                                                            onUpdatePreferences { p -> p.copy(mangaWebtoonSidePadding = sidePadding) }
                                                        },
                                                    )
                                                }
                                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.25f), thickness = 0.5.dp)
                                            }
                                            ReaderFlatSwitchRow(
                                                title = t("RTL double-page spreads", "Páginas dobles D→I"),
                                                checked = doublePageRtl,
                                                onCheckedChange = {
                                                    doublePageRtl = it
                                                    onUpdatePreferences { p -> p.copy(mangaDoublePageRtl = it) }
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
                                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.25f), thickness = 0.5.dp)
                                            ReaderFlatSwitchRow(
                                                title = t("Incognito mode", "Modo incógnito"),
                                                checked = incognito,
                                                onCheckedChange = {
                                                    incognito = it
                                                    onUpdatePreferences { p -> p.copy(mangaIncognito = it) }
                                                },
                                            )
                                        }
                                    } else {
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

                                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)

                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            ReaderSettingsSectionHeader(t("Performance", "Rendimiento"))
                                            Spacer(Modifier.height(4.dp))
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(t("Preload pages", "Páginas para precargar"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                                Text("$preloadPages", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = Ink.Accent)
                                            }
                                            ReaderSlimSlider(
                                                value = preloadPages.toFloat(),
                                                valueRange = 1f..10f,
                                                onValueChange = {
                                                    preloadPages = it.roundToInt()
                                                    onUpdatePreferences { p -> p.copy(mangaPreloadPages = preloadPages) }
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
                currentWidthDp = leftPanelWidthDp,
                minWidthDp = DesktopAppPreferences.MIN_READER_PANEL_DP.toFloat(),
                maxWidthDp = DesktopAppPreferences.MAX_READER_PANEL_DP.toFloat(),
                dragDirection = 1f,
                onWidthPreview = { leftPanelWidthDp = it },
                onWidthCommit = { committed -> onUpdatePreferences { it.copy(readerPanelWidthDp = committed) } },
            )
        }

        // Main Manga Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { canvasSize = it }
                .background(bg),
        ) {
            when {
                loadError != null -> {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("Could not load chapter", "No se ha podido cargar el capítulo"), style = MaterialTheme.typography.titleLarge, color = Ink.Error)
                        Spacer(Modifier.height(6.dp))
                        Text(loadError!!, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        TextButton(onClick = { retry++ }) { Text(t("Retry", "Reintentar")) }
                    }
                }
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Ink.Accent)
                mode == MangaReaderMode.WEBTOON -> {
                    val flatSlices = remember(layoutPages) {
                        layoutPages.flatMap { p -> p.slices.map { p to it } }
                    }
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = flatSlices.indexOfFirst { it.first.index == currentPage }.coerceAtLeast(0))
                    val webHScroll = rememberScrollState()
                    var webViewportSize by remember { mutableStateOf(IntSize.Zero) }
                    var webContentWidth by remember { mutableStateOf(0) }
                    var pendingWebZoom by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }
                    var pendingWebPrevW by remember { mutableStateOf(0) }

                    LaunchedEffect(scrollTarget) {
                        val target = scrollTarget ?: return@LaunchedEffect
                        listState.scrollToItem(flatSlices.indexOfFirst { it.first.index == target }.coerceAtLeast(0))
                        scrollTarget = null
                    }
                    LaunchedEffect(listState) {
                        // Prepending slices for a tall previous page changes list indices during resume.
                        snapshotFlow { listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key }.collect { key ->
                            if (pendingWebZoom == null) {
                                (key as? String)?.substringBefore(':')?.toIntOrNull()?.let { currentPage = it }
                            }
                        }
                    }
                    LaunchedEffect(pendingWebZoom) {
                        val (itemIdx, targetOffset, targetX) = pendingWebZoom ?: return@LaunchedEffect
                        if (webContentWidth == pendingWebPrevW) {
                            withTimeoutOrNull(120L) {
                                snapshotFlow { webContentWidth }.first { it != pendingWebPrevW }
                            }
                        }
                        webHScroll.scrollTo(targetX.coerceIn(0, webHScroll.maxValue))
                        if (targetOffset >= 0) {
                            listState.scrollToItem(itemIdx, targetOffset)
                        } else {
                            listState.scrollToItem(itemIdx, 0)
                            listState.scrollBy(targetOffset.toFloat())
                        }
                        pendingWebZoom = null
                    }

                    LaunchedEffect(zoomPreset) {
                        if (zoomPreset != ReaderZoomPreset.CUSTOM) {
                            webHScroll.scrollTo(0)
                        }
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { webViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = effectiveZoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.25f, 5.0f)
                                if (abs(newZoom - oldZoom) > 0.001f) {
                                    val ratio = newZoom / oldZoom
                                    val mouseX = change.position.x
                                    val mouseY = change.position.y
                                    val targetX = computeCursorZoomScroll(
                                        currentScrollPx = webHScroll.value,
                                        cursorPx = mouseX,
                                        viewportPx = webViewportSize.width.toFloat(),
                                        oldContentPx = webContentWidth.toFloat(),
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
                                        pendingWebPrevW = webContentWidth
                                        pendingWebZoom = Triple(hitItem.index, targetOffset, targetX)
                                    }
                                    setCustomZoom(newZoom)
                                }
                                change.consume()
                            },
                    ) {
                        val width = (maxWidth - sidePadding.dp.coerceAtMost(maxWidth * 0.4f) * 2) * effectiveZoom
                        val webTopPad = if (progressBarPosition == ReaderProgressBarPosition.TOP) 72.dp else 0.dp
                        val webBotPad = if (progressBarPosition == ReaderProgressBarPosition.BOTTOM) 84.dp else 24.dp
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxHeight()
                                .horizontalScroll(webHScroll),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .width(width)
                                    .fillMaxHeight()
                                    .onSizeChanged { webContentWidth = it.width },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                contentPadding = PaddingValues(top = webTopPad, bottom = webBotPad),
                            ) {
                                items(flatSlices, key = { (p, s) -> "${p.index}:${s.sliceIndex}" }) { (page, slice) ->
                                    MangaPageImage(
                                        page = page,
                                        cache = bitmapCache,
                                        slice = slice,
                                        onRetry = { retryPage(page.index) },
                                        onShown = { shown[page.index] = true },
                                        modifier = Modifier.fillMaxWidth().aspectRatio(slice.aspectRatio),
                                    )
                                }
                                if (nextChapter != null) {
                                    item {
                                        Spacer(Modifier.height(24.dp))
                                        Button(
                                            onClick = { activeChapter = nextChapter },
                                            colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                        ) {
                                            Text("${t("Next", "Siguiente")}: ${nextChapter.name}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val spread = spreads.getOrNull(currentSlot) ?: DoublePageSpread(listOf(currentPage))
                    val ordered = if (spread.pageIndices.size == 2 && isRtl) spread.pageIndices.asReversed() else spread.pageIndices
                    val mangaHScroll = rememberScrollState()
                    val mangaVScroll = rememberScrollState()
                    var mangaViewportSize by remember { mutableStateOf(IntSize.Zero) }
                    var mangaContentSize by remember { mutableStateOf(IntSize.Zero) }
                    var pendingMangaZoom by remember { mutableStateOf<Triple<Int, Int, IntSize>?>(null) }

                    LaunchedEffect(currentSlot, zoomPreset) {
                        if (zoomPreset != ReaderZoomPreset.CUSTOM) {
                            mangaHScroll.scrollTo(0)
                            mangaVScroll.scrollTo(0)
                        }
                    }
                    LaunchedEffect(pendingMangaZoom) {
                        val (tx, ty, prevSize) = pendingMangaZoom ?: return@LaunchedEffect
                        if (mangaContentSize == prevSize) {
                            withTimeoutOrNull(120L) {
                                snapshotFlow { mangaContentSize }.first { it != prevSize }
                            }
                        }
                        mangaHScroll.scrollTo(tx.coerceIn(0, mangaHScroll.maxValue))
                        mangaVScroll.scrollTo(ty.coerceIn(0, mangaVScroll.maxValue))
                        pendingMangaZoom = null
                    }

                    val mangaTopPad = mangaTopPadDp.dp
                    val mangaBotPad = mangaBotPadDp.dp
                    val mangaStartPad = mangaStartPadDp.dp
                    val mangaEndPad = mangaEndPadDp.dp
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { mangaViewportSize = it }
                            .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
                                val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                                if (!ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                                val deltaY = change.scrollDelta.y
                                val oldZoom = effectiveZoom
                                val factor = (1f - deltaY * 0.14f).coerceIn(0.65f, 1.45f)
                                val newZoom = (oldZoom * factor).coerceIn(0.25f, 5.0f)
                                if (abs(newZoom - oldZoom) > 0.001f) {
                                    val ratio = newZoom / oldZoom
                                    val targetX = computeCursorZoomScroll(
                                        currentScrollPx = mangaHScroll.value,
                                        cursorPx = change.position.x,
                                        viewportPx = mangaViewportSize.width.toFloat(),
                                        oldContentPx = mangaContentSize.width.toFloat(),
                                        ratio = ratio,
                                    )
                                    val targetY = computeCursorZoomScroll(
                                        currentScrollPx = mangaVScroll.value,
                                        cursorPx = change.position.y,
                                        viewportPx = mangaViewportSize.height.toFloat(),
                                        oldContentPx = mangaContentSize.height.toFloat(),
                                        ratio = ratio,
                                    )
                                    pendingMangaZoom = Triple(targetX, targetY, mangaContentSize)
                                    setCustomZoom(newZoom)
                                }
                                change.consume()
                            },
                    ) {
                        val comfortW = (maxWidth - mangaStartPad - mangaEndPad).coerceAtLeast(160.dp)
                        val comfortH = (maxHeight - mangaTopPad - mangaBotPad).coerceAtLeast(160.dp)
                        val perW = if (ordered.size == 2) (comfortW - 8.dp).coerceAtLeast(2.dp) / 2f else comfortW
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (zoomPreset == ReaderZoomPreset.ACTUAL_100) {
                                        Modifier.padding(start = mangaStartPad, end = mangaEndPad, top = mangaTopPad, bottom = mangaBotPad)
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .horizontalScroll(mangaHScroll)
                                    .then(if (hasLongStrip) Modifier else Modifier.verticalScroll(mangaVScroll)),
                            ) {
                                Row(
                                    modifier = Modifier.onSizeChanged { mangaContentSize = it },
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    for (pIdx in ordered) {
                                        val page = layoutPages.getOrNull(pIdx) ?: continue
                                        if (page.longStrip) {
                                            key(pIdx) {
                                                LazyColumn(Modifier.width(perW.coerceAtMost(960.dp) * effectiveZoom).height(comfortH)) {
                                                    items(page.slices) { slice ->
                                                        MangaPageImage(page, bitmapCache, Modifier.fillMaxWidth().aspectRatio(slice.aspectRatio),
                                                            onRetry = { retryPage(pIdx) }, onShown = { shown[pIdx] = true }, slice = slice)
                                                    }
                                                }
                                            }
                                            continue
                                        }
                                        val aspect = page.width.toFloat() / page.height.coerceAtLeast(1)
                                        val fitH = min(comfortH.value, perW.value / aspect) * effectiveZoom
                                        val fitW = fitH * aspect
                                        MangaPageImage(
                                            page = page,
                                            cache = bitmapCache,
                                            onRetry = { retryPage(page.index) },
                                            onShown = { shown[page.index] = true },
                                            modifier = Modifier.size(fitW.dp, fitH.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (dimming > 0.01f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming)))
            }

            // Sleek customizable chapter/page progress bar (no page arrows, fixed width independent of chapter title)
            DesktopReaderProgressBar(
                position = progressBarPosition,
                currentPage = currentPage,
                pageCount = pages.size,
                title = activeChapter.name,
                rtl = isRtl && mode != MangaReaderMode.WEBTOON,
                onScrubToPage = { target -> goTo(target) },
                secondaryAction = if (prevChapter != null || nextChapter != null) {
                    {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (prevChapter != null) {
                                Text(
                                    t("Prev Ch.", "Cap. ant."),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Ink.Accent,
                                    modifier = Modifier.clickable { activeChapter = prevChapter },
                                )
                            }
                            if (nextChapter != null) {
                                Text(
                                    t("Next Ch.", "Cap. sig."),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Ink.Accent,
                                    modifier = Modifier.clickable { activeChapter = nextChapter },
                                )
                            }
                        }
                    }
                } else null,
            )

            if (miniHud && pages.isNotEmpty()) {
                val timeStr = remember(currentPage) { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
                DesktopReaderMiniHud(
                    label = "${activeChapter.name} · ${currentPage + 1}/${pages.size} · $timeStr",
                    lightBackground = background == MangaBackground.INK && palette.isLight,
                )
            }

            toastMessage?.let { msg ->
                DesktopReaderToast(msg)
            }
        }
    }
}

@Composable
private fun MangaPageImage(
    page: MangaPage,
    cache: DesktopMangaBitmapCache,
    modifier: Modifier,
    onRetry: () -> Unit,
    onShown: () -> Unit,
    slice: ImageStripSlice? = null,
) {
    var bmp by remember(page, slice, cache) { mutableStateOf(cache.peek(page.index, page.file, slice)) }
    var failed by remember(page, slice) { mutableStateOf(page.failed) }
    LaunchedEffect(page, slice, cache) {
        val file = page.file ?: return@LaunchedEffect
        val existing = cache.peek(page.index, file, slice)
        if (existing != null) {
            bmp = existing
            onShown()
            return@LaunchedEffect
        }
        val decoded = cache.load(page.index, file, slice, page.slices)
        bmp = decoded
        if (decoded == null) failed = true else onShown()
    }
    val img = bmp
    if (img != null) {
        Image(img, contentDescription = null, contentScale = if (slice == null) ContentScale.Fit else ContentScale.FillBounds,
            filterQuality = FilterQuality.Medium, modifier = modifier)
    } else {
        Box(modifier.background(Ink.Surface), contentAlignment = Alignment.Center) {
            if (failed) TextButton(onClick = onRetry) { Text(t("Page failed · Retry", "Error de página · Reintentar")) }
            else CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Muted, modifier = Modifier.size(22.dp))
        }
    }
}
