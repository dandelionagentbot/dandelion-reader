package app.dandelion.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class EditorialTab(
    val key: String,
    val label: String,
    val count: Int? = null,
    val countTint: Color? = null,
)

/**
 * Editorial underline tab strip for scrollable categories/shelves/sources (zero pills).
 */
@Composable
fun EditorialScrollableTabBar(
    tabs: List<EditorialTab>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    tabSpacing: Dp = 20.dp,
    showDivider: Boolean = true,
) {
    val scrollState = rememberScrollState()
    val tabBounds = remember { mutableStateMapOf<String, Pair<Int, Int>>() }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val selectedBounds = tabBounds[selectedKey]
    LaunchedEffect(selectedKey, viewportWidthPx, selectedBounds) {
        val bounds = selectedBounds ?: return@LaunchedEffect
        if (viewportWidthPx <= 0) return@LaunchedEffect
        val (left, right) = bounds
        val current = scrollState.value
        val marginPx = 24
        val target = when {
            left < current -> (left - marginPx).coerceAtLeast(0)
            right > current + viewportWidthPx -> (right - viewportWidthPx + marginPx).coerceAtLeast(0)
            else -> return@LaunchedEffect
        }
        scrollState.animateScrollTo(target.coerceIn(0, scrollState.maxValue.coerceAtLeast(target)))
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { viewportWidthPx = it.width }
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(tabSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab.key == selectedKey
                EditorialUnderlineTabItem(
                    label = tab.label,
                    count = tab.count,
                    countTint = tab.countTint,
                    selected = isSelected,
                    onClick = { onSelect(tab.key) },
                    modifier = Modifier.onGloballyPositioned { coords ->
                        val left = coords.positionInParent().x.toInt()
                        val right = left + coords.size.width
                        val next = left to right
                        if (tabBounds[tab.key] != next) tabBounds[tab.key] = next
                    },
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
        }
    }
}

/**
 * Editorial equal-width underline tab bar for 2-4 primary sections (e.g. Sources / Extensions / Migrate,
 * Contents / Bookmarks / Highlights, All / Books / Manga). Guarantees uniform tab height & alignment.
 */
@Composable
fun EditorialEqualTabBar(
    tabs: List<EditorialTab>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab.key == selectedKey
                EditorialUnderlineTabItem(
                    label = tab.label,
                    count = tab.count,
                    countTint = tab.countTint,
                    selected = isSelected,
                    onClick = { onSelect(tab.key) },
                    modifier = Modifier.weight(1f),
                    fillIndicator = true,
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
        }
    }
}

@Composable
private fun EditorialUnderlineTabItem(
    label: String,
    count: Int?,
    countTint: Color?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillIndicator: Boolean = false,
) {
    Column(
        modifier = modifier
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Ink.Accent else Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count != null) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (countTint != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = countTint ?: if (selected) Ink.Accent.copy(alpha = 0.85f) else Ink.Muted.copy(alpha = 0.7f),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .then(if (fillIndicator) Modifier.fillMaxWidth(0.55f) else Modifier.width(26.dp))
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(if (selected) Ink.Accent else Color.Transparent),
        )
    }
}

/**
 * Flat segmented tray matching ModePicker / AppThemePicker (replaces raw Material3 FilterChip rows).
 */
@Composable
fun <T> SegmentedRowPicker(
    options: List<T>,
    selected: T,
    labelOf: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val compact = options.size >= 5
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { option ->
            val active = option == selected
            Surface(
                onClick = { onSelect(option) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .semantics { this.selected = active },
                shape = RoundedCornerShape(7.dp),
                color = if (active) Ink.Accent.copy(alpha = .15f) else Color.Transparent,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = if (compact) 4.dp else 8.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = labelOf(option),
                        style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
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

data class ActiveFilterItem(
    val label: String,
    val clearDescription: String,
    val onClear: () -> Unit,
)

/**
 * Compact borderless inline active-filter bar replacing bulky Material3 InputChip rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InlineActiveFilterBar(
    items: List<ActiveFilterItem>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = item.onClear)
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.label,
                    color = Ink.Accent,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Symbols.Close,
                    contentDescription = item.clearDescription,
                    tint = Ink.Accent.copy(alpha = 0.72f),
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

/**
 * Architectural flush cover corner badge docked directly to the cover corner (zero floating pill gap).
 */
@Composable
fun CoverCornerTag(
    shape: Shape,
    modifier: Modifier = Modifier,
    containerColor: Color = Ink.Background.copy(alpha = 0.88f),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

/**
 * Compact borderless dropdown trigger for consolidated filter bars (e.g. Shelfmark Sort / Format / Provider).
 */
@Composable
fun InlineDropdownTrigger(
    label: String,
    active: Boolean,
    expanded: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    menuContent: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onExpand)
                .padding(end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                color = if (active) Ink.Accent else Ink.Muted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp),
            )
            Icon(
                imageVector = Symbols.Down,
                contentDescription = null,
                tint = if (active) Ink.Accent else Ink.Muted,
                modifier = Modifier.size(14.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            containerColor = Ink.Raised,
            content = menuContent,
        )
    }
}

/**
 * Clean inline dot-separated tappable metadata links (e.g. genres or tags, replacing pill walls).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InlineTappableMetadataRow(
    items: List<String>,
    onClickItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { idx, value ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = value,
                    color = Ink.Text.copy(alpha = 0.84f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onClickItem(value) }
                        .padding(vertical = 2.dp),
                )
                if (idx < items.lastIndex) {
                    Text(
                        text = "·",
                        color = Ink.Muted.copy(alpha = 0.65f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}
