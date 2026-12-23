package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun LazyGridFastScrollbar(
    state: LazyGridState,
    itemCount: Int,
    headerCount: Int = 0,
    modifier: Modifier = Modifier,
    listIndexForItem: ((Int) -> Int)? = null,
    labelForItem: ((Int) -> String)? = null,
) {
    val totalItems by remember(state) { derivedStateOf { state.layoutInfo.totalItemsCount } }
    val visibleCount by remember(state) { derivedStateOf { state.layoutInfo.visibleItemsInfo.size } }
    val scrollable = itemCount >= 8 && totalItems > visibleCount + 2
    val scrollFraction by remember(state, headerCount, scrollable) {
        derivedStateOf {
            if (!scrollable) 0f
            else {
                val maxIndex = (totalItems - visibleCount).coerceAtLeast(1)
                val adjustedFirst = (state.firstVisibleItemIndex - headerCount).coerceAtLeast(0)
                val adjustedMax = (maxIndex - headerCount).coerceAtLeast(1)
                (adjustedFirst.toFloat() / adjustedMax.toFloat()).coerceIn(0f, 1f)
            }
        }
    }
    val scope = rememberCoroutineScope()
    val currentTotalItems by rememberUpdatedState(totalItems)
    val currentItemCount by rememberUpdatedState(itemCount)
    val currentHeaderCount by rememberUpdatedState(headerCount)
    val currentIndexMapper by rememberUpdatedState(listIndexForItem)
    FastScrollbarOverlay(
        visible = scrollable,
        isScrolling = state.isScrollInProgress,
        scrollFraction = scrollFraction,
        modifier = modifier,
        labelForFraction = labelForItem?.let { provider ->
            { frac ->
                val count = currentItemCount
                val idx = ((frac * (count - 1)).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))
                provider(idx)
            }
        },
        onDragFraction = { frac ->
            val count = currentItemCount
            val dataIdx = ((frac * (count - 1)).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))
            val mapped = currentIndexMapper?.invoke(dataIdx) ?: (currentHeaderCount + dataIdx)
            val targetItem = mapped.coerceIn(0, (currentTotalItems - 1).coerceAtLeast(0))
            scope.launch { state.scrollToItem(targetItem) }
        },
    )
}

@Composable
fun LazyListFastScrollbar(
    state: LazyListState,
    itemCount: Int,
    headerCount: Int = 0,
    modifier: Modifier = Modifier,
    listIndexForItem: ((Int) -> Int)? = null,
    labelForItem: ((Int) -> String)? = null,
) {
    val totalItems by remember(state) { derivedStateOf { state.layoutInfo.totalItemsCount } }
    val visibleCount by remember(state) { derivedStateOf { state.layoutInfo.visibleItemsInfo.size } }
    val scrollable = itemCount >= 10 && totalItems > visibleCount + 2
    val scrollFraction by remember(state, headerCount, scrollable) {
        derivedStateOf {
            if (!scrollable) 0f
            else {
                val maxIndex = (totalItems - visibleCount).coerceAtLeast(1)
                val adjustedFirst = (state.firstVisibleItemIndex - headerCount).coerceAtLeast(0)
                val adjustedMax = (maxIndex - headerCount).coerceAtLeast(1)
                (adjustedFirst.toFloat() / adjustedMax.toFloat()).coerceIn(0f, 1f)
            }
        }
    }
    val scope = rememberCoroutineScope()
    val currentTotalItems by rememberUpdatedState(totalItems)
    val currentItemCount by rememberUpdatedState(itemCount)
    val currentHeaderCount by rememberUpdatedState(headerCount)
    val currentIndexMapper by rememberUpdatedState(listIndexForItem)
    FastScrollbarOverlay(
        visible = scrollable,
        isScrolling = state.isScrollInProgress,
        scrollFraction = scrollFraction,
        modifier = modifier,
        labelForFraction = labelForItem?.let { provider ->
            { frac ->
                val count = currentItemCount
                val idx = ((frac * (count - 1)).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))
                provider(idx)
            }
        },
        onDragFraction = { frac ->
            val count = currentItemCount
            val dataIdx = ((frac * (count - 1)).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))
            val mapped = currentIndexMapper?.invoke(dataIdx) ?: (currentHeaderCount + dataIdx)
            val targetItem = mapped.coerceIn(0, (currentTotalItems - 1).coerceAtLeast(0))
            scope.launch { state.scrollToItem(targetItem) }
        },
    )
}

@Composable
private fun FastScrollbarOverlay(
    visible: Boolean,
    isScrolling: Boolean,
    scrollFraction: Float,
    modifier: Modifier = Modifier,
    labelForFraction: ((Float) -> String)? = null,
    onDragFraction: (Float) -> Unit,
) {
    if (!visible) return
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(scrollFraction) }
    var showThumb by remember { mutableStateOf(false) }
    var trackHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(isScrolling, dragging) {
        if (isScrolling || dragging) {
            showThumb = true
        } else {
            delay(1100)
            showThumb = false
        }
    }

    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val alpha by animateFloatAsState(
        targetValue = if (showThumb || dragging) 1f else 0f,
        animationSpec = tween(durationMillis = if (!animEnabled) 0 else if (showThumb || dragging) 120 else 320),
        label = "fastScrollAlpha",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (dragging) 6.dp else 4.dp,
        animationSpec = tween(if (animEnabled) 120 else 0),
        label = "fastScrollWidth",
    )

    val thumbHeightDp = 46.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val activeFraction = if (dragging) dragFraction else scrollFraction
    val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val thumbOffsetY = (activeFraction * usableTrackPx).roundToInt()

    val currentThumbOffsetY by rememberUpdatedState(thumbOffsetY)
    val currentUsableTrackPx by rememberUpdatedState(usableTrackPx)
    val currentShowThumb by rememberUpdatedState(showThumb)
    val currentDragging by rememberUpdatedState(dragging)
    val currentOnDrag by rememberUpdatedState(onDragFraction)
    val activeLabel = remember(dragging, activeFraction, labelForFraction) {
        if (dragging) labelForFraction?.invoke(activeFraction)?.takeIf { it.isNotBlank() } else null
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(34.dp)
            .semantics {
                contentDescription = app.dandelion.reader.i18n.tr("Fast scroll bar", "Barra de desplazamiento rápido")
                stateDescription = "${(activeFraction * 100f).roundToInt()}%"
            }
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(thumbHeightPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val hitThumb = currentShowThumb || currentDragging
                    if (!hitThumb) return@awaitEachGesture
                    // Only grab if near the thumb vertically or along the active scrollbar track
                    val distToThumb = kotlin.math.abs(down.position.y - (currentThumbOffsetY + thumbHeightPx / 2f))
                    if (distToThumb > thumbHeightPx * 1.4f && down.position.x < size.width * 0.2f) {
                        return@awaitEachGesture
                    }
                    down.consume()
                    dragging = true
                    try {
                        fun updateAt(y: Float) {
                            val frac = ((y - thumbHeightPx / 2f) / currentUsableTrackPx).coerceIn(0f, 1f)
                            dragFraction = frac
                            currentOnDrag(frac)
                        }
                        updateAt(down.position.y)
                        drag(down.id) { change ->
                            change.consume()
                            updateAt(change.position.y)
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        if (alpha > 0.01f) {
            Box(
                Modifier
                    .offset { IntOffset(0, thumbOffsetY) }
                    .padding(end = 4.dp)
                    .width(thumbWidth)
                    .height(thumbHeightDp)
                    .alpha(alpha)
                    .clip(RoundedCornerShape(50))
                    .background(if (dragging) Ink.Accent else Ink.Muted.copy(alpha = .68f)),
            )
            if (activeLabel != null) {
                Surface(
                    color = Ink.Raised.copy(alpha = .96f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    shadowElevation = 3.dp,
                    modifier = Modifier
                        .offset { IntOffset(-with(density) { 26.dp.roundToPx() }, thumbOffsetY + with(density) { 6.dp.roundToPx() }) }
                        .wrapContentWidth(unbounded = true, align = Alignment.End),
                ) {
                    Text(
                        activeLabel,
                        color = Ink.Accent,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp).widthIn(max = 160.dp),
                    )
                }
            }
        }
    }
}
