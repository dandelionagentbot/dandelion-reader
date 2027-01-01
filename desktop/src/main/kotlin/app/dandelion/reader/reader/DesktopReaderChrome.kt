package app.dandelion.reader.reader

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font as PlatformFileFont
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.*
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import java.io.File
import java.util.concurrent.ConcurrentHashMap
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
            val isTop = position == ReaderProgressBarPosition.TOP
            val alignment = if (isTop) Alignment.TopCenter else Alignment.BottomCenter
            Column(
                modifier = Modifier
                    .align(alignment)
                    .fillMaxWidth()
                    .background(Ink.Surface),
            ) {
                if (!isTop) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.65f), thickness = 0.5.dp)
                }
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 760.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // Dedicated metadata row — fixed height so title presence/length NEVER resizes the bar.
                        Row(
                            modifier = Modifier.fillMaxWidth().height(18.dp),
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
                if (isTop) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.65f), thickness = 0.5.dp)
                }
            }
        }

        ReaderProgressBarPosition.LEFT,
        ReaderProgressBarPosition.RIGHT,
        -> {
            val isLeft = position == ReaderProgressBarPosition.LEFT
            val alignment = if (isLeft) Alignment.CenterStart else Alignment.CenterEnd
            Row(
                modifier = Modifier
                    .align(alignment)
                    .fillMaxHeight()
                    .width(38.dp)
                    .background(Ink.Surface),
            ) {
                if (!isLeft) {
                    VerticalDivider(color = Ink.Line.copy(alpha = 0.65f), thickness = 0.5.dp)
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 20.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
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
                if (isLeft) {
                    VerticalDivider(color = Ink.Line.copy(alpha = 0.65f), thickness = 0.5.dp)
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

/** Quiet editorial section eyebrow for Reader Display settings. */
@Composable
fun ReaderSettingsSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(),
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.85.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink.Muted.copy(alpha = 0.82f),
        modifier = modifier,
    )
}

/**
 * Crisp equal-width editorial underline sub-tabs for in-reader quick options panels
 * (zero pill containers or boxed buttons).
 */
@Composable
fun ReaderQuickUnderlineTabs(
    tabs: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { (key, label) ->
                val active = key == selectedKey
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onSelect(key) }
                        .padding(top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Ink.Accent else Ink.Muted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(7.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.62f)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(if (active) Ink.Accent else Color.Transparent),
                    )
                }
            }
        }
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
    }
}

/** Shared brightness dimming slider row with quick Reset link and accent percentage readout. */
@Composable
fun ReaderDimmingControlRow(
    dimming: Float,
    valueRange: ClosedFloatingPointRange<Float> = 0f..0.65f,
    onDimmingChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                t("Brightness dimming", "Atenuación de brillo"),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            if (dimming > 0.005f) {
                Text(
                    t("Reset", "Restablecer"),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onDimmingChange(0f) }
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                "${(dimming * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = Ink.Accent,
            )
        }
        ReaderSlimSlider(
            value = dimming,
            valueRange = valueRange,
            onValueChange = onDimmingChange,
        )
    }
}

/**
 * Uniform hairline-divided selector for ReadingMode:
 * - 3 modes (EPUB): single 1x3 equal-width row (icon over label) so every option has identical width.
 * - 4 modes (PDF): balanced 2x2 equal-width grid with crisp internal hairlines and zero stretched orphan cells.
 */
@Composable
fun ReaderModeSegmentedGrid(
    selected: ReadingMode,
    onSelect: (ReadingMode) -> Unit,
    modifier: Modifier = Modifier,
    modes: List<ReadingMode> = ReadingMode.entries,
) {
    val shape = RoundedCornerShape(8.dp)
    if (modes.size <= 3) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
                .height(IntrinsicSize.Min),
        ) {
            modes.forEachIndexed { idx, mode ->
                val active = mode == selected
                val icon = when (mode) {
                    ReadingMode.CONTINUOUS -> Symbols.Continuous
                    ReadingMode.BOOK -> Symbols.Book
                    ReadingMode.PAPER -> Symbols.Paper
                    ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onSelect(mode) }
                        .padding(horizontal = 4.dp, vertical = 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, tint = if (active) Ink.Accent else Ink.Muted, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = mode.localizedLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) Ink.Accent else Ink.Muted,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (idx < modes.lastIndex) {
                    VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                }
            }
        }
    } else {
        val rows = remember(modes) { modes.chunked(2) }
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
        ) {
            rows.forEachIndexed { rowIdx, rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                ) {
                    rowModes.forEachIndexed { colIdx, mode ->
                        val active = mode == selected
                        val icon = when (mode) {
                            ReadingMode.CONTINUOUS -> Symbols.Continuous
                            ReadingMode.BOOK -> Symbols.Book
                            ReadingMode.PAPER -> Symbols.Paper
                            ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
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
                        if (colIdx < rowModes.lastIndex) {
                            VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                        }
                    }
                }
                if (rowIdx < rows.lastIndex) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                }
            }
        }
    }
}

/**
 * Uniform hairline-divided swatch strip for PageTheme (4 equal-width columns).
 */
@Composable
fun ReaderPageThemeTray(
    selected: PageTheme,
    onSelect: (PageTheme) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        PageTheme.entries.forEachIndexed { idx, theme ->
            val active = theme == selected
            val fill = DesktopPageThemeFilter.pageFillColor(theme)
            val ring = if (active) Ink.Accent else if (theme == PageTheme.NIGHT) Ink.Warm.copy(alpha = 0.65f) else Ink.Line
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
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
            if (idx < PageTheme.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

/**
 * Uniform hairline-divided 2x2 selector for MangaReaderMode (4 equal-width cells).
 */
@Composable
fun MangaReaderModeSegmentedGrid(
    selected: MangaReaderMode,
    onSelect: (MangaReaderMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { MangaReaderMode.entries.chunked(2) }
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
    ) {
        rows.forEachIndexed { rowIdx, rowModes ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                rowModes.forEachIndexed { colIdx, mode ->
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
                            .fillMaxHeight()
                            .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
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
                    if (colIdx < rowModes.lastIndex) {
                        VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
            if (rowIdx < rows.lastIndex) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

/**
 * Uniform hairline-divided 2x2 swatch selector for MangaBackground (4 equal-width cells).
 */
@Composable
fun MangaBackgroundSegmentedGrid(
    selected: MangaBackground,
    onSelect: (MangaBackground) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { MangaBackground.entries.chunked(2) }
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
    ) {
        rows.forEachIndexed { rowIdx, rowBgs ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                rowBgs.forEachIndexed { colIdx, bg ->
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
                            .fillMaxHeight()
                            .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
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
                                .border(0.85.dp, if (active) Ink.Accent else Ink.Line, CircleShape),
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
                    if (colIdx < rowBgs.lastIndex) {
                        VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
            if (rowIdx < rows.lastIndex) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

/**
 * Uniform 1x5 equal-width selector for ReaderProgressBarPosition with miniature edge-position
 * glyphs so every button has identical width (zero uneven 2-over-3 rows or gaps).
 */
@Composable
fun ReaderProgressBarPositionPicker(
    selected: ReaderProgressBarPosition,
    onSelect: (ReaderProgressBarPosition) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lang = LocalAppLanguage.current
    val shape = RoundedCornerShape(8.dp)
    val options = ReaderProgressBarPosition.entries
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        options.forEachIndexed { idx, pos ->
            val active = pos == selected
            val label = when (pos) {
                ReaderProgressBarPosition.BOTTOM -> tr("Bottom", "Abajo", lang)
                ReaderProgressBarPosition.TOP -> tr("Top", "Arriba", lang)
                ReaderProgressBarPosition.LEFT -> tr("Left", "Izq.", lang)
                ReaderProgressBarPosition.RIGHT -> tr("Right", "Der.", lang)
                ReaderProgressBarPosition.HIDDEN -> tr("Off", "Oculta", lang)
            }
            val glyphTint = if (active) Ink.Accent else Ink.Muted
            val frameTint = if (active) Ink.Accent.copy(alpha = 0.45f) else Ink.Line
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(pos) }
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Canvas(modifier = Modifier.size(width = 16.dp, height = 12.dp)) {
                    val strokeW = 1.dp.toPx()
                    drawRoundRect(
                        color = frameTint,
                        topLeft = Offset(strokeW / 2f, strokeW / 2f),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        style = Stroke(width = strokeW),
                    )
                    val barStroke = 2.dp.toPx()
                    val pad = 2.2.dp.toPx()
                    when (pos) {
                        ReaderProgressBarPosition.BOTTOM -> drawLine(
                            color = glyphTint,
                            start = Offset(pad, size.height - pad),
                            end = Offset(size.width - pad, size.height - pad),
                            strokeWidth = barStroke,
                            cap = StrokeCap.Round,
                        )
                        ReaderProgressBarPosition.TOP -> drawLine(
                            color = glyphTint,
                            start = Offset(pad, pad),
                            end = Offset(size.width - pad, pad),
                            strokeWidth = barStroke,
                            cap = StrokeCap.Round,
                        )
                        ReaderProgressBarPosition.LEFT -> drawLine(
                            color = glyphTint,
                            start = Offset(pad, pad),
                            end = Offset(pad, size.height - pad),
                            strokeWidth = barStroke,
                            cap = StrokeCap.Round,
                        )
                        ReaderProgressBarPosition.RIGHT -> drawLine(
                            color = glyphTint,
                            start = Offset(size.width - pad, pad),
                            end = Offset(size.width - pad, size.height - pad),
                            strokeWidth = barStroke,
                            cap = StrokeCap.Round,
                        )
                        ReaderProgressBarPosition.HIDDEN -> drawLine(
                            color = glyphTint.copy(alpha = 0.75f),
                            start = Offset(pad, size.height - pad),
                            end = Offset(size.width - pad, pad),
                            strokeWidth = 1.3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = label,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = if (active) Ink.Accent else Ink.Muted,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < options.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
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

/** Clean flat reader toggle row with a sleek desktop-proportioned toggle switch. */
@Composable
fun ReaderFlatSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    val thumbOffset by animateDpAsState(targetValue = if (checked) 15.dp else 2.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = Ink.Text)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
            }
        }
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(19.dp)
                .clip(CircleShape)
                .background(if (checked) Ink.Accent else Ink.Raised)
                .border(
                    width = 0.6.dp,
                    color = if (checked) Ink.Accent else Ink.Line,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(if (checked) Ink.OnAccent else Ink.Muted.copy(alpha = 0.85f)),
            )
        }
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

/**
 * 3-state zoom preset cycle for the reader zoom percentage button:
 * 100% -> Fit Width (fill screen horizontally) -> Fit Height (fill screen vertically) -> 100%.
 */
enum class ReaderZoomPreset {
    ACTUAL_100,
    FIT_WIDTH,
    FIT_HEIGHT,
    CUSTOM,
}

fun nextZoomPreset(current: ReaderZoomPreset): ReaderZoomPreset = when (current) {
    ReaderZoomPreset.ACTUAL_100 -> ReaderZoomPreset.FIT_WIDTH
    ReaderZoomPreset.FIT_WIDTH -> ReaderZoomPreset.FIT_HEIGHT
    ReaderZoomPreset.FIT_HEIGHT -> ReaderZoomPreset.ACTUAL_100
    ReaderZoomPreset.CUSTOM -> ReaderZoomPreset.ACTUAL_100
}

fun ReaderZoomPreset.toastLabel(zoom: Float): String {
    val pct = "${(zoom * 100f).roundToInt()}%"
    return when (this) {
        ReaderZoomPreset.ACTUAL_100 -> tr("Zoom: 100%", "Zoom: 100%")
        ReaderZoomPreset.FIT_WIDTH -> tr("Fit width ($pct)", "Ajustar al ancho ($pct)")
        ReaderZoomPreset.FIT_HEIGHT -> tr("Fit height ($pct)", "Ajustar al alto ($pct)")
        ReaderZoomPreset.CUSTOM -> tr("Zoom: $pct", "Zoom: $pct")
    }
}

/**
 * Computes the exact zoom multiplier needed to fill [viewportW] horizontally or [viewportH] vertically
 * for a page/spread whose baseline 100% dimensions are [baseContentW] x [baseContentH] plus [fixedGapW]
 * (the non-scaled gap between paired pages).
 */
internal fun computeFitZoom(
    preset: ReaderZoomPreset,
    viewportW: Float,
    viewportH: Float,
    baseContentW: Float,
    baseContentH: Float,
    fixedGapW: Float = 0f,
    minZoom: Float = 0.25f,
    maxZoom: Float = 6.0f,
): Float = when (preset) {
    ReaderZoomPreset.ACTUAL_100 -> 1f
    ReaderZoomPreset.FIT_WIDTH -> {
        val availW = (viewportW - fixedGapW - 2f).coerceAtLeast(40f)
        (availW / baseContentW.coerceAtLeast(1f)).coerceIn(minZoom, maxZoom)
    }
    ReaderZoomPreset.FIT_HEIGHT -> {
        val availH = (viewportH - 2f).coerceAtLeast(40f)
        (availH / baseContentH.coerceAtLeast(1f)).coerceIn(minZoom, maxZoom)
    }
    ReaderZoomPreset.CUSTOM -> 1f
}

/** Shared 56dp left-rail icon button across PDF, EPUB, and Manga desktop readers. */
@Composable
internal fun ReaderRailIconButton(
    icon: ImageVector,
    tooltip: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) Ink.Raised else Color.Transparent)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = tooltip,
            tint = if (active) Ink.Accent else Ink.Muted,
            modifier = Modifier.size(19.dp),
        )
    }
}

/**
 * Fixed, always-visible Highlighter & Drawing Pen rail buttons shared across Desktop PDF & EPUB readers.
 * Uses distinct broad chisel-marker ([Symbols.Highlighter]) vs upright fountain-pen nib ([Symbols.Draw])
 * icons with live color indicator dots.
 */
@Composable
internal fun DesktopReaderAnnotationRailButtons(
    highlighterActive: Boolean,
    highlightColorArgb: Int,
    onToggleHighlighter: () -> Unit,
    drawingActive: Boolean,
    drawingColorArgb: Int,
    onToggleDrawing: () -> Unit,
) {
    val cleanHl = PdfHighlightColors.sanitizeColor(highlightColorArgb)
    val cleanDr = DrawingColors.sanitizeColor(drawingColorArgb)

    // Fixed Highlighter pen tool button
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (highlighterActive) Color(cleanHl).copy(alpha = 0.20f) else Color.Transparent)
            .border(
                width = if (highlighterActive) 1.dp else 0.dp,
                color = if (highlighterActive) Color(cleanHl).copy(alpha = 0.78f) else Color.Transparent,
                shape = RoundedCornerShape(9.dp),
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onToggleHighlighter),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Symbols.Highlighter,
            contentDescription = t("Toggle highlighter pen", "Activar resaltador"),
            tint = if (highlighterActive) Color(cleanHl) else Ink.Muted,
            modifier = Modifier.size(19.dp),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .size(6.5.dp)
                .clip(CircleShape)
                .background(Color(cleanHl))
                .border(0.6.dp, Ink.Surface, CircleShape),
        )
    }

    // Fixed Drawing pen tool button
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (drawingActive) Color(cleanDr).copy(alpha = 0.20f) else Color.Transparent)
            .border(
                width = if (drawingActive) 1.dp else 0.dp,
                color = if (drawingActive) Color(cleanDr).copy(alpha = 0.78f) else Color.Transparent,
                shape = RoundedCornerShape(9.dp),
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onToggleDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Symbols.Draw,
            contentDescription = t("Toggle drawing tool", "Activar herramienta de dibujo"),
            tint = if (drawingActive) Color(cleanDr) else Ink.Muted,
            modifier = Modifier.size(19.dp),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .size(6.5.dp)
                .clip(CircleShape)
                .background(Color(cleanDr))
                .border(0.6.dp, Ink.Surface, CircleShape),
        )
    }
}

/**
 * Unified zoom percentage button + zoom-in/zoom-out rail controls.
 * Clicking the percentage pill cycles 100% -> Fit Width -> Fit Height -> 100%.
 */
@Composable
internal fun ReaderRailZoomControls(
    zoom: Float,
    preset: ReaderZoomPreset,
    onCyclePreset: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    zoomInTooltip: String = t("Zoom in (Ctrl++)", "Acercar (Ctrl++)"),
    zoomOutTooltip: String = t("Zoom out (Ctrl+-)", "Alejar (Ctrl+-)"),
) {
    val isFitPreset = preset == ReaderZoomPreset.FIT_WIDTH || preset == ReaderZoomPreset.FIT_HEIGHT
    val badge = when (preset) {
        ReaderZoomPreset.FIT_WIDTH -> t("Width", "Ancho")
        ReaderZoomPreset.FIT_HEIGHT -> t("Height", "Alto")
        else -> null
    }
    Column(
        modifier = Modifier
            .width(46.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isFitPreset) Ink.Accent.copy(alpha = 0.14f) else Ink.Raised.copy(alpha = 0.55f))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onCyclePreset)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "${(zoom * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isFitPreset) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isFitPreset) Ink.Accent else Ink.Text,
            maxLines = 1,
            softWrap = false,
        )
        if (badge != null) {
            Text(
                text = badge,
                fontSize = 9.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Medium,
                color = Ink.Accent,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
    ReaderRailIconButton(Symbols.Add, zoomInTooltip, onClick = onZoomIn)
    ReaderRailIconButton(Symbols.Minus, zoomOutTooltip, onClick = onZoomOut)
}

/** Unified docked left-panel container used by both Desktop PDF and EPUB readers. */
@Composable
internal fun DesktopReaderLeftPanelShell(
    title: String,
    subtitle: String,
    widthDp: Float,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Ink.Background,
        modifier = Modifier.width(widthDp.dp).fillMaxHeight(),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Symbols.Close,
                        contentDescription = t("Close panel", "Cerrar panel"),
                        tint = Ink.Muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.Line)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/** Unified top-end return bar after TOC / internal link / search jumps. */
@Composable
internal fun BoxScope.DesktopReaderReturnPill(
    label: String,
    onReturn: () -> Unit,
    onDismiss: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Ink.Surface.copy(alpha = 0.95f),
        border = BorderStroke(0.75.dp, Ink.Line),
        shadowElevation = 4.dp,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = if (onDismiss != null) 4.dp else 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onReturn)
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Symbols.Back, null, tint = Ink.Accent, modifier = Modifier.size(14.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, color = Ink.Text)
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                    Icon(Symbols.Close, t("Dismiss", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

/** Unified frameless top-start Mini-HUD typography across PDF, EPUB, and Manga readers (zero pill box). */
@Composable
internal fun BoxScope.DesktopReaderMiniHud(
    label: String,
    lightBackground: Boolean = false,
) {
    Text(
        text = label,
        color = if (lightBackground) Color(0xBB262B29) else Color(0xD9EAECE6),
        style = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
            shadow = Shadow(
                color = if (lightBackground) Color(0x80FFFFFF) else Color(0xB3000000),
                offset = Offset(0f, 1f),
                blurRadius = 3f,
            ),
        ),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** Unified bottom-end toast notification across PDF and EPUB readers. */
@Composable
internal fun BoxScope.DesktopReaderToast(message: String) {
    Surface(
        color = Ink.Raised,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Ink.Line),
        modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/**
 * Loads and caches custom `.ttf`/`.otf` [FontFamily] instances on Compose Desktop (Skiko).
 */
object DesktopCustomFontLoader {
    private val cache = ConcurrentHashMap<String, FontFamily>()

    fun validate(file: File): Boolean = runCatching {
        java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, file)
        true
    }.getOrDefault(false)

    fun load(file: File): FontFamily? {
        if (!file.isFile || file.length() <= 12) return null
        val key = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        cache[key]?.let { return it }
        return runCatching {
            // Validate with AWT first so corrupt fonts never crash Skiko native layer
            java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, file)
            val family = FontFamily(
                PlatformFileFont(file = file, weight = FontWeight.Normal, style = FontStyle.Normal),
                PlatformFileFont(file = file, weight = FontWeight.Medium, style = FontStyle.Normal),
                PlatformFileFont(file = file, weight = FontWeight.SemiBold, style = FontStyle.Normal),
                PlatformFileFont(file = file, weight = FontWeight.Bold, style = FontStyle.Normal),
                PlatformFileFont(file = file, weight = FontWeight.Normal, style = FontStyle.Italic),
                PlatformFileFont(file = file, weight = FontWeight.Bold, style = FontStyle.Italic),
            )
            cache[key] = family
            family
        }.getOrNull()
    }
}
