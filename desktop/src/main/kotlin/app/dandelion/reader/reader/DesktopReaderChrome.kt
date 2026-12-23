package app.dandelion.reader.reader

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.*
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import kotlin.math.roundToInt

@Composable
@ReadOnlyComposable
fun ReaderProgressBarPosition.localizedLabel(): String = when (this) {
    ReaderProgressBarPosition.BOTTOM -> t("Bottom", "Abajo")
    ReaderProgressBarPosition.TOP -> t("Top", "Arriba")
    ReaderProgressBarPosition.LEFT -> t("Left", "Izq.")
    ReaderProgressBarPosition.RIGHT -> t("Right", "Der.")
    ReaderProgressBarPosition.HIDDEN -> t("Off", "Oculta")
}

/**
 * Sleek, minimal reading progress bar for Desktop PDF and Manga readers.
 *
 * - Never includes next/previous page arrows.
 * - Never changes width when the section/chapter title changes length (the title sits in its own
 *   row above the full-width scrubber, or cleanly separated in side-rail modes).
 * - Uses a refined thin 3dp track with an unobtrusive accent thumb matching Android's reader.
 */
@Composable
fun BoxScope.DesktopReaderProgressBar(
    position: ReaderProgressBarPosition,
    currentPage: Int,
    pageCount: Int,
    title: String?,
    rtl: Boolean = false,
    onScrubToPage: (Int) -> Unit,
    onPageCounterClick: (() -> Unit)? = null,
    secondaryAction: (@Composable RowScope.() -> Unit)? = null,
    counterTextOverride: String? = null,
) {
    if (position == ReaderProgressBarPosition.HIDDEN || pageCount <= 0) return

    val fraction = if (pageCount <= 1) 1f else (currentPage.toFloat() / (pageCount - 1)).coerceIn(0f, 1f)
    val percent = ((currentPage + 1).toFloat() / pageCount.coerceAtLeast(1) * 100f).roundToInt().coerceIn(0, 100)

    when (position) {
        ReaderProgressBarPosition.BOTTOM,
        ReaderProgressBarPosition.TOP,
        -> {
            val alignment = if (position == ReaderProgressBarPosition.TOP) Alignment.TopCenter else Alignment.BottomCenter
            Surface(
                color = Ink.Surface.copy(alpha = 0.88f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.65f)),
                modifier = Modifier
                    .align(alignment)
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .widthIn(max = 620.dp)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Dedicated metadata row — fixed height so title presence/length NEVER resizes the bar.
                    Row(
                        modifier = Modifier.fillMaxWidth().height(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = title?.takeIf { it.isNotBlank() }.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        secondaryAction?.invoke(this)
                        Text(
                            text = counterTextOverride ?: "${currentPage + 1} / $pageCount · $percent%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = Ink.Text,
                            maxLines = 1,
                            softWrap = false,
                            modifier = if (onPageCounterClick != null) {
                                Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onPageCounterClick)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            } else {
                                Modifier
                            },
                        )
                    }

                    // Full-width slim scrubber track (fixed width independent of title length)
                    SlimHorizontalScrubber(
                        fraction = fraction,
                        enabled = pageCount > 1,
                        rtl = rtl,
                        onFractionChange = { f ->
                            val target = (f * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                            onScrubToPage(target)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        ReaderProgressBarPosition.LEFT,
        ReaderProgressBarPosition.RIGHT,
        -> {
            val alignment = if (position == ReaderProgressBarPosition.LEFT) Alignment.CenterStart else Alignment.CenterEnd
            Surface(
                color = Ink.Surface.copy(alpha = 0.88f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.65f)),
                modifier = Modifier
                    .align(alignment)
                    .padding(horizontal = 12.dp, vertical = 24.dp)
                    .width(40.dp)
                    .heightIn(min = 200.dp, max = 440.dp)
                    .fillMaxHeight(0.6f),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(vertical = 12.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${currentPage + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = Ink.Text,
                        maxLines = 1,
                        modifier = if (onPageCounterClick != null) {
                            Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(onClick = onPageCounterClick)
                                .padding(horizontal = 2.dp, vertical = 1.dp)
                        } else {
                            Modifier
                        },
                    )

                    SlimVerticalScrubber(
                        fraction = fraction,
                        enabled = pageCount > 1,
                        onFractionChange = { f ->
                            val target = (f * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                            onScrubToPage(target)
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )

                    Text(
                        text = "$pageCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Muted,
                        maxLines = 1,
                    )
                }
            }
        }

        ReaderProgressBarPosition.HIDDEN -> {}
    }
}

@Composable
private fun SlimHorizontalScrubber(
    fraction: Float,
    enabled: Boolean,
    rtl: Boolean,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableStateOf(1f) }
    val latestOnChange by rememberUpdatedState(onFractionChange)
    val latestRtl by rememberUpdatedState(rtl)

    fun xToFraction(x: Float): Float {
        val raw = (x / trackWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return if (latestRtl) 1f - raw else raw
    }

    val visualFrac = fraction.coerceIn(0f, 1f)
    val thumbSize = if (dragging || hovered) 12.dp else 9.dp
    val trackHeight = if (dragging || hovered) 4.dp else 3.dp

    BoxWithConstraints(
        modifier = modifier
            .height(20.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .hoverable(interactionSource)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset -> latestOnChange(xToFraction(offset.x)) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        latestOnChange(xToFraction(offset.x))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        latestOnChange(xToFraction(change.position.x))
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val barWidth = maxWidth
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(CircleShape)
                .background(Ink.Line.copy(alpha = 0.7f)),
            contentAlignment = if (rtl) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(visualFrac)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (enabled) Ink.Accent else Ink.Muted),
            )
        }
        val thumbPos = if (rtl) 1f - visualFrac else visualFrac
        val thumbOffset = ((barWidth - thumbSize) * thumbPos).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(thumbSize)
                .clip(CircleShape)
                .background(if (enabled) Ink.Accent else Ink.Muted),
        )
    }
}

@Composable
private fun SlimVerticalScrubber(
    fraction: Float,
    enabled: Boolean,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var trackHeightPx by remember { mutableStateOf(1f) }
    val latestOnChange by rememberUpdatedState(onFractionChange)

    fun yToFraction(y: Float): Float = (y / trackHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

    val visualFrac = fraction.coerceIn(0f, 1f)
    val thumbSize = if (dragging || hovered) 12.dp else 9.dp
    val trackWidth = if (dragging || hovered) 4.dp else 3.dp

    BoxWithConstraints(
        modifier = modifier
            .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
            .hoverable(interactionSource)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset -> latestOnChange(yToFraction(offset.y)) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        latestOnChange(yToFraction(offset.y))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        latestOnChange(yToFraction(change.position.y))
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                )
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        val barHeight = maxHeight
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(trackWidth)
                .clip(CircleShape)
                .background(Ink.Line.copy(alpha = 0.7f)),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(visualFrac)
                    .clip(CircleShape)
                    .background(if (enabled) Ink.Accent else Ink.Muted),
            )
        }
        val thumbOffset = ((barHeight - thumbSize) * visualFrac).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .offset(y = thumbOffset)
                .size(thumbSize)
                .clip(CircleShape)
                .background(if (enabled) Ink.Accent else Ink.Muted),
        )
    }
}

/**
 * Clean Android-style flat 2x2 segmented tray for ReadingMode (zero individual bordered pills).
 */
@Composable
fun ReaderModeSegmentedGrid(
    selected: ReadingMode,
    onSelect: (ReadingMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { ReadingMode.entries.chunked(2) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { rowModes ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                rowModes.forEach { mode ->
                    val active = mode == selected
                    val icon = when (mode) {
                        ReadingMode.CONTINUOUS -> Symbols.Continuous
                        ReadingMode.BOOK -> Symbols.Book
                        ReadingMode.BOOK_RTL -> Symbols.Book
                        ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onSelect(mode) }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(icon, null, tint = if (active) Ink.Accent else Ink.Muted, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = mode.localizedLabel(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Ink.Accent else Ink.Muted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Clean Android-style flat segmented swatch tray for PDF PageTheme (zero individual bordered pills).
 */
@Composable
fun ReaderPageThemeTray(
    selected: PageTheme,
    onSelect: (PageTheme) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        PageTheme.entries.forEach { theme ->
            val active = theme == selected
            val fill = DesktopPageThemeFilter.pageFillColor(theme)
            val ring = if (active) Ink.Accent else if (theme == PageTheme.NIGHT) Ink.Warm.copy(alpha = 0.65f) else Ink.Line
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(fill)
                        .border(1.2.dp, ring, CircleShape),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = theme.localizedLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) Ink.Accent else Ink.Muted,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Clean Android-style flat 2x2 segmented tray for MangaReaderMode.
 */
@Composable
fun MangaReaderModeSegmentedGrid(
    selected: MangaReaderMode,
    onSelect: (MangaReaderMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { MangaReaderMode.entries.chunked(2) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { rowModes ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                rowModes.forEach { mode ->
                    val active = mode == selected
                    val icon = when (mode) {
                        MangaReaderMode.WEBTOON -> Symbols.Webtoon
                        MangaReaderMode.PAGED_RTL -> Symbols.Book
                        MangaReaderMode.PAGED_LTR -> Symbols.Book
                        MangaReaderMode.DOUBLE_PAGE -> Symbols.DoublePage
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onSelect(mode) }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(icon, null, tint = if (active) Ink.Accent else Ink.Muted, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = mode.localizedLabel(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Ink.Accent else Ink.Muted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Clean Android-style flat 2x2 segmented swatch tray for MangaBackground.
 */
@Composable
fun MangaBackgroundSegmentedGrid(
    selected: MangaBackground,
    onSelect: (MangaBackground) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { MangaBackground.entries.chunked(2) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { rowBgs ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                rowBgs.forEach { bg ->
                    val active = bg == selected
                    val swatch = when (bg) {
                        MangaBackground.INK -> Ink.Background
                        MangaBackground.DARK_INK -> Color(0xFF0D1011)
                        MangaBackground.BLACK -> Color.Black
                        MangaBackground.GRAY -> Color(0xFF1E2224)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onSelect(bg) }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(0.75.dp, if (active) Ink.Accent else Ink.Line, CircleShape),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = bg.localizedLabel(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Ink.Accent else Ink.Muted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Clean flat 2-row segmented selector for ReaderProgressBarPosition so full labels
 * ("Bottom", "Top", "Left", "Right", "Off" / Spanish equivalents) never truncate even
 * in narrow reader sidebars.
 */
@Composable
fun ReaderProgressBarPositionPicker(
    selected: ReaderProgressBarPosition,
    onSelect: (ReaderProgressBarPosition) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lang = LocalAppLanguage.current
    val rows = remember {
        listOf(
            listOf(ReaderProgressBarPosition.BOTTOM, ReaderProgressBarPosition.TOP),
            listOf(ReaderProgressBarPosition.LEFT, ReaderProgressBarPosition.RIGHT, ReaderProgressBarPosition.HIDDEN),
        )
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                rowItems.forEach { pos ->
                    val active = pos == selected
                    val label = when (pos) {
                        ReaderProgressBarPosition.BOTTOM -> tr("Bottom", "Abajo", lang)
                        ReaderProgressBarPosition.TOP -> tr("Top", "Arriba", lang)
                        ReaderProgressBarPosition.LEFT -> tr("Left", "Izquierda", lang)
                        ReaderProgressBarPosition.RIGHT -> tr("Right", "Derecha", lang)
                        ReaderProgressBarPosition.HIDDEN -> tr("Hidden", "Oculta", lang)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onSelect(pos) }
                            .padding(horizontal = 6.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Ink.Accent else Ink.Muted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Sleek thin slider for reader settings (matching the quiet Android aesthetic without bulky M3 handles). */
@Composable
fun ReaderSlimSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    SlimHorizontalScrubber(
        fraction = fraction,
        enabled = true,
        rtl = false,
        onFractionChange = { f ->
            onValueChange((valueRange.start + f * span).coerceIn(valueRange.start, valueRange.endInclusive))
        },
        modifier = modifier.fillMaxWidth(),
    )
}

/** Clean flat reader toggle row matching Android's ReaderSettingsSwitchRow. */
@Composable
fun ReaderFlatSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Computes the new 1D scroll offset after zooming centered content by [ratio] (`newZoom / oldZoom`)
 * so the content pixel currently under [cursorPx] (relative to the viewport) stays under [cursorPx].
 */
internal fun computeCursorZoomScroll(
    currentScrollPx: Int,
    cursorPx: Float,
    viewportPx: Float,
    oldContentPx: Float,
    ratio: Float,
): Int {
    val vp = viewportPx.coerceAtLeast(1f)
    val oldC = oldContentPx.coerceAtLeast(1f)
    val oldPad = maxOf(0f, (vp - oldC) / 2f)
    val contentCoord = currentScrollPx + cursorPx - oldPad
    val newC = oldC * ratio
    val newPad = maxOf(0f, (vp - newC) / 2f)
    return (contentCoord * ratio + newPad - cursorPx).roundToInt().coerceAtLeast(0)
}

/**
 * Computes the new horizontal scroll offset for a scrollable column whose width is
 * `max(viewportPx, pagePx + startPadPx + endPadPx)` with the page centered inside the padded area.
 */
internal fun computeCenteredColumnZoomScroll(
    currentScrollPx: Int,
    cursorPx: Float,
    viewportPx: Float,
    oldPagePx: Float,
    startPadPx: Float,
    endPadPx: Float,
    ratio: Float,
): Int {
    val vp = viewportPx.coerceAtLeast(1f)
    val oldColW = maxOf(vp, oldPagePx + startPadPx + endPadPx)
    val newColW = maxOf(vp, oldPagePx * ratio + startPadPx + endPadPx)
    val oldCenter = (oldColW + startPadPx - endPadPx) / 2f
    val newCenter = (newColW + startPadPx - endPadPx) / 2f
    val dxFromCenter = (currentScrollPx + cursorPx) - oldCenter
    return (newCenter + dxFromCenter * ratio - cursorPx).roundToInt().coerceAtLeast(0)
}
