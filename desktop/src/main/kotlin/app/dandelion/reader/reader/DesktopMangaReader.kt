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
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.LocalAppPalette
import app.dandelion.reader.ui.Symbols
import app.dandelion.reader.ui.mangaBackgroundColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.roundToInt

private enum class MangaLeftTab(val label: String) {
    CHAPTERS("Chapters"),
    DISPLAY("Display"),
}

private data class DecodedMangaPage(
    val index: Int,
    val file: File,
    val width: Int,
    val height: Int,
    val slices: List<ImageStripSlice>,
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopMangaReader(
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    initialChapter: MangaChapterEntity,
    preferences: DesktopAppPreferences,
    loadPages: suspend (MangaChapterEntity) -> Result<List<File>>,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onUpdateChapterProgress: (MangaChapterEntity, Boolean?, Int?) -> Unit,
    onRecordSession: (ReadingSessionEntity) -> Unit,
    onToggleFullscreen: () -> Unit,
    onClose: () -> Unit,
    initialPanelOpen: Boolean = false,
) {
    val palette = LocalAppPalette.current
    val focusRequester = remember { FocusRequester() }
    val orderedChapters = remember(chapters) { sortMangaChaptersAscending(chapters) }

    var activeChapter by remember(initialChapter.id) { mutableStateOf(initialChapter) }
    var pages by remember(activeChapter.id) { mutableStateOf<List<DecodedMangaPage>>(emptyList()) }
    var loading by remember(activeChapter.id) { mutableStateOf(true) }
    var loadError by remember(activeChapter.id) { mutableStateOf<String?>(null) }

    var mode by remember { mutableStateOf(series.readerModeOverride ?: preferences.mangaReaderMode) }
    var background by remember { mutableStateOf(preferences.mangaReaderBackground) }
    var sidePadding by remember { mutableStateOf(preferences.mangaWebtoonSidePadding) }
    var dimming by remember { mutableStateOf(preferences.mangaDimming) }
    var miniHud by remember { mutableStateOf(preferences.readerMiniHud) }
    var zoom by remember { mutableStateOf(1f) }
    var currentPage by remember(activeChapter.id) { mutableStateOf(activeChapter.lastPageRead.coerceAtLeast(0)) }

    var leftPanelOpen by remember { mutableStateOf(initialPanelOpen) }
    var leftTab by remember { mutableStateOf(MangaLeftTab.CHAPTERS) }

    val sessionStartMs = remember(series.id) { System.currentTimeMillis() }
    val visitedPages = remember(series.id) { mutableSetOf(0) }

    LaunchedEffect(activeChapter.id) {
        loading = true
        loadError = null
        loadPages(activeChapter).onSuccess { files ->
            val measured = withContext(Dispatchers.IO) {
                files.mapIndexed { idx, file ->
                    val img = runCatching { ImageIO.read(file) }.getOrNull()
                    val w = img?.width ?: 1000
                    val h = img?.height ?: 1400
                    DecodedMangaPage(
                        index = idx,
                        file = file,
                        width = w,
                        height = h,
                        slices = DesktopTilingMath.computeStripSlices(idx, w, h),
                    )
                }
            }
            pages = measured
            currentPage = activeChapter.lastPageRead.coerceIn(0, (measured.size - 1).coerceAtLeast(0))
            loading = false
        }.onFailure {
            loadError = it.message ?: tr("Unable to load chapter pages.", "No se han podido cargar las páginas del capítulo.")
            loading = false
        }
    }

    DisposableEffect(series.id) {
        onDispose {
            val now = System.currentTimeMillis()
            val dur = now - sessionStartMs
            if (dur >= 5_000L && !preferences.mangaIncognito) {
                onRecordSession(
                    ReadingSessionEntity(
                        bookId = series.id,
                        bookTitle = series.title,
                        startedAt = sessionStartMs,
                        endedAt = now,
                        durationMs = dur,
                        pagesRead = visitedPages.size.coerceAtLeast(1),
                        startPage = 0,
                        endPage = currentPage,
                        dayKey = localDayKey(now),
                    ),
                )
            }
        }
    }

    LaunchedEffect(currentPage, pages.size, activeChapter.id) {
        if (pages.isNotEmpty()) {
            visitedPages += currentPage
            val finished = currentPage >= pages.lastIndex
            onUpdateChapterProgress(activeChapter, if (finished) true else null, currentPage)
        }
    }

    val spreads = remember(pages, mode) {
        if (mode == MangaReaderMode.DOUBLE_PAGE) {
            DesktopTilingMath.pairDoublePages(pages.map { it.width to it.height })
        } else {
            pages.indices.map { DoublePageSpread(listOf(it)) }
        }
    }
    val currentSlot = remember(spreads, currentPage) {
        spreads.indexOfFirst { currentPage in it.pageIndices }.coerceAtLeast(0)
    }
    val chapterIdx = orderedChapters.indexOfFirst { it.id == activeChapter.id }
    val prevChapter = orderedChapters.getOrNull(chapterIdx - 1)
    val nextChapter = orderedChapters.getOrNull(chapterIdx + 1)
    val isRtl = mode == MangaReaderMode.PAGED_RTL || (mode == MangaReaderMode.DOUBLE_PAGE && preferences.mangaDoublePageRtl)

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
                currentPage = next.coerceIn(0, pages.lastIndex)
            }
        }
    }

    val bg = mangaBackgroundColor(background, palette)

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
                    ev.isCtrlPressed && (ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> { zoom = (zoom + 0.15f).coerceAtMost(2.5f); true }
                    ev.isCtrlPressed && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> { zoom = (zoom - 0.15f).coerceAtLeast(0.5f); true }
                    ev.isCtrlPressed && ev.key == Key.Zero -> { zoom = 1f; true }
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
                Text("${(zoom * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Muted, modifier = Modifier.clickable { zoom = 1f })
                ReaderRailIconButton(Symbols.Add, t("Zoom in", "Acercar"), onClick = { zoom = (zoom + 0.15f).coerceAtMost(2.5f) })
                ReaderRailIconButton(Symbols.Down, t("Zoom out", "Alejar"), onClick = { zoom = (zoom - 0.15f).coerceAtLeast(0.5f) })
            }
        }
        VerticalDivider(color = Ink.Line)

        // Docked Left Panel
        if (leftPanelOpen) {
            Surface(color = Ink.Background, modifier = Modifier.width(284.dp).fillMaxHeight()) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(series.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(activeChapter.name, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { leftPanelOpen = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = Ink.Line)
                    Spacer(Modifier.height(10.dp))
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
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                                Text(t("READER MODE", "MODO DE LECTURA"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                MangaReaderMode.entries.forEach { m ->
                                    val active = m == mode
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) Ink.Raised else Ink.Surface)
                                            .border(1.dp, if (active) Ink.Accent else Ink.Line, RoundedCornerShape(8.dp))
                                            .clickable {
                                                mode = m
                                                onUpdatePreferences { it.copy(mangaReaderMode = m) }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(m.localizedLabel(), style = MaterialTheme.typography.bodySmall, color = if (active) Ink.Accent else Ink.Text)
                                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(16.dp))
                                    }
                                }
                                Text(t("BACKGROUND", "FONDO"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                MangaBackground.entries.forEach { b ->
                                    val active = b == background
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) Ink.Raised else Ink.Surface)
                                            .clickable {
                                                background = b
                                                onUpdatePreferences { it.copy(mangaReaderBackground = b) }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(b.localizedLabel(), style = MaterialTheme.typography.bodySmall, color = if (active) Ink.Accent else Ink.Text)
                                        if (active) Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(16.dp))
                                    }
                                }
                                if (mode == MangaReaderMode.WEBTOON) {
                                    Column {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(t("Webtoon side padding", "Margen lateral de webtoon"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                            Text("${sidePadding}dp", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                        }
                                        Slider(
                                            value = sidePadding.toFloat(),
                                            onValueChange = {
                                                sidePadding = it.roundToInt()
                                                onUpdatePreferences { p -> p.copy(mangaWebtoonSidePadding = sidePadding) }
                                            },
                                            valueRange = 0f..360f,
                                        )
                                    }
                                }
                                Column {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodySmall, color = Ink.Text)
                                        Text("${(dimming * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                    }
                                    Slider(
                                        value = dimming,
                                        onValueChange = {
                                            dimming = it
                                            onUpdatePreferences { p -> p.copy(mangaDimming = dimming) }
                                        },
                                        valueRange = 0f..0.65f,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            VerticalDivider(color = Ink.Line)
        }

        // Main Manga Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(bg)
                .onPointerEvent(PointerEventType.Scroll) { ev ->
                    val deltaY = ev.changes.firstOrNull()?.scrollDelta?.y ?: return@onPointerEvent
                    if (ev.keyboardModifiers.isCtrlPressed) {
                        zoom = (zoom - deltaY * 0.12f).coerceIn(0.5f, 2.5f)
                    } else if (mode != MangaReaderMode.WEBTOON) {
                        if (deltaY > 0.2f) stepPage(if (isRtl) -1 else 1)
                        else if (deltaY < -0.2f) stepPage(if (isRtl) 1 else -1)
                    }
                },
        ) {
            when {
                loadError != null -> {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("Could not load chapter", "No se ha podido cargar el capítulo"), style = MaterialTheme.typography.titleLarge, color = Ink.Error)
                        Spacer(Modifier.height(6.dp))
                        Text(loadError!!, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    }
                }
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Ink.Accent)
                mode == MangaReaderMode.WEBTOON -> {
                    val flatSlices = remember(pages) {
                        pages.flatMap { p -> p.slices.map { p to it } }
                    }
                    val listState = rememberLazyListState()
                    LaunchedEffect(listState.firstVisibleItemIndex, flatSlices) {
                        flatSlices.getOrNull(listState.firstVisibleItemIndex)?.let { (page, _) ->
                            currentPage = page.index
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = sidePadding.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        contentPadding = PaddingValues(bottom = 84.dp),
                    ) {
                        items(flatSlices, key = { (p, s) -> "${p.file.path}:${s.key}" }) { (page, slice) ->
                            MangaSliceImage(
                                file = page.file,
                                slice = slice,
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
                else -> {
                    val spread = spreads.getOrNull(currentSlot) ?: DoublePageSpread(listOf(currentPage))
                    val ordered = if (spread.pageIndices.size == 2 && isRtl) spread.pageIndices.asReversed() else spread.pageIndices
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val availW = maxWidth
                        val availH = (maxHeight - 52.dp).coerceAtLeast(240.dp)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for (pIdx in ordered) {
                                val page = pages.getOrNull(pIdx) ?: continue
                                val aspect = (page.width.toFloat() / page.height.coerceAtLeast(1)).coerceIn(0.35f, 2.2f)
                                val perW = if (ordered.size == 2) (availW - 8.dp) / 2f else availW
                                val fitH = min(availH.value, perW.value / aspect) * zoom
                                val fitW = fitH * aspect
                                MangaFullPageImage(
                                    file = page.file,
                                    modifier = Modifier.size(fitW.dp, fitH.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (dimming > 0.01f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming)))
            }

            // Bottom chapter/page scrubber
            if (pages.isNotEmpty()) {
                Surface(
                    color = Ink.Surface.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Ink.Line),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (prevChapter != null) {
                            TextButton(onClick = { activeChapter = prevChapter }) { Text(t("Prev Ch.", "Cap. ant.")) }
                        }
                        Text("${currentPage + 1} / ${pages.size}", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
                        Slider(
                            value = if (pages.size <= 1) 0f else currentPage.toFloat() / (pages.size - 1),
                            onValueChange = { f -> currentPage = (f * (pages.size - 1)).roundToInt() },
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(thumbColor = Ink.Accent, activeTrackColor = Ink.Accent),
                        )
                        Text(mode.localizedLabel(), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                        if (nextChapter != null) {
                            TextButton(onClick = { activeChapter = nextChapter }) { Text(t("Next Ch.", "Cap. sig.")) }
                        }
                    }
                }
            }

            if (miniHud && pages.isNotEmpty()) {
                val timeStr = remember(currentPage) { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(14.dp),
                ) {
                    Text(
                        "${activeChapter.name} · ${currentPage + 1}/${pages.size} · $timeStr",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFEAECE6),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MangaFullPageImage(file: File, modifier: Modifier = Modifier) {
    var bmp by remember(file.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file.path) {
        bmp = withContext(Dispatchers.IO) {
            runCatching { ImageIO.read(file)?.toComposeImageBitmap() }.getOrNull()
        }
    }
    val img = bmp
    if (img != null) {
        Image(img, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
    } else {
        Box(modifier.background(Ink.Surface), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Muted, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun MangaSliceImage(file: File, slice: ImageStripSlice, modifier: Modifier = Modifier) {
    var bmp by remember(file.path, slice.key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file.path, slice.key) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val full = ImageIO.read(file) ?: return@runCatching null
                val y = slice.topPx.coerceIn(0, full.height - 1)
                val h = slice.sliceHeightPx.coerceIn(1, full.height - y)
                val sub = if (slice.sliceCount <= 1) full else full.getSubimage(0, y, full.width, h)
                sub.toComposeImageBitmap()
            }.getOrNull()
        }
    }
    val img = bmp
    if (img != null) {
        Image(img, contentDescription = null, contentScale = ContentScale.FillWidth, modifier = modifier)
    } else {
        Box(modifier.background(Ink.Surface))
    }
}
