package app.dandelion.reader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.*
import java.awt.Cursor
import kotlin.math.roundToInt

enum class DesktopDestination {
    BOOKS_LIBRARY,
    BOOKS_READING,
    BOOKS_BROWSE,
    BOOKS_DOWNLOADED,
    MANGA_LIBRARY,
    MANGA_UPDATES,
    MANGA_BROWSE,
    MANGA_DOWNLOADED,
    STATS,
    SERVERS,
    SETTINGS,
}

data class LeftColumnBadges(
    val booksTotal: Int = 0,
    val booksReading: Int = 0,
    val booksBrowseActive: Int = 0,
    val booksDownloaded: Int = 0,
    val mangaTotal: Int = 0,
    val mangaUnreadUpdates: Int = 0,
    val mangaDownloaded: Int = 0,
    val activeFilters: Boolean = false,
    val syncing: Boolean = false,
    val incognito: Boolean = false,
)

fun sidebarIconFor(id: SidebarItemId): ImageVector = when (id) {
    SidebarItemId.NAV_BOOKS_LIBRARY -> Symbols.Library
    SidebarItemId.NAV_BOOKS_READING -> Symbols.Book
    SidebarItemId.NAV_BOOKS_BROWSE -> Symbols.Browse
    SidebarItemId.NAV_BOOKS_DOWNLOADED -> Symbols.Downloaded
    SidebarItemId.NAV_MANGA_LIBRARY -> Symbols.Manga
    SidebarItemId.NAV_MANGA_UPDATES -> Symbols.Updates
    SidebarItemId.NAV_MANGA_BROWSE -> Symbols.Browse
    SidebarItemId.NAV_MANGA_DOWNLOADED -> Symbols.Downloaded
    SidebarItemId.ACTION_SYNC -> Symbols.Refresh
    SidebarItemId.ACTION_IMPORT_PDF -> Symbols.File
    SidebarItemId.ACTION_ADD_FOLDER -> Symbols.FolderAdd
    SidebarItemId.ACTION_IMPORT_COMIC -> Symbols.File
    SidebarItemId.ACTION_ADD_COMIC_FOLDER -> Symbols.FolderAdd
    SidebarItemId.ACTION_FILTERS -> Symbols.Filter
    SidebarItemId.ACTION_INCOGNITO -> Symbols.Incognito
    SidebarItemId.ACTION_OPEN_DOWNLOADS -> Symbols.Export
    SidebarItemId.UTIL_STATS -> Symbols.History
    SidebarItemId.UTIL_SERVERS -> Symbols.Server
    SidebarItemId.UTIL_SETTINGS -> Symbols.Settings
}

/**
 * Manga icon with a subtle corner badge differentiating Local mode ("L", warm) from Server mode ("S", accent).
 */
@Composable
fun DesktopMangaModeIcon(
    localMode: Boolean,
    tint: Color,
    size: androidx.compose.ui.unit.Dp = 18.dp,
    contentDescription: String? = null,
    badgeRingColor: Color = Ink.Surface,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Icon(Symbols.Manga, contentDescription, tint = tint, modifier = Modifier.size(size))
        val badgeSize = (size.value * 0.56f).coerceIn(9.5f, 12.5f).dp
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 3.dp, y = 2.dp)
                .size(badgeSize)
                .clip(CircleShape)
                .background(badgeRingColor)
                .padding(1.dp)
                .clip(CircleShape)
                .background(if (localMode) Ink.Warm else Ink.Accent)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (localMode) "L" else "S",
                color = Ink.OnAccent,
                fontSize = (badgeSize.value * 0.62f).sp,
                lineHeight = (badgeSize.value * 0.68f).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

fun sidebarDestinationFor(id: SidebarItemId): DesktopDestination? = when (id) {
    SidebarItemId.NAV_BOOKS_LIBRARY -> DesktopDestination.BOOKS_LIBRARY
    SidebarItemId.NAV_BOOKS_READING -> DesktopDestination.BOOKS_READING
    SidebarItemId.NAV_BOOKS_BROWSE -> DesktopDestination.BOOKS_BROWSE
    SidebarItemId.NAV_BOOKS_DOWNLOADED -> DesktopDestination.BOOKS_DOWNLOADED
    SidebarItemId.NAV_MANGA_LIBRARY -> DesktopDestination.MANGA_LIBRARY
    SidebarItemId.NAV_MANGA_UPDATES -> DesktopDestination.MANGA_UPDATES
    SidebarItemId.NAV_MANGA_BROWSE -> DesktopDestination.MANGA_BROWSE
    SidebarItemId.NAV_MANGA_DOWNLOADED -> DesktopDestination.MANGA_DOWNLOADED
    SidebarItemId.UTIL_STATS -> DesktopDestination.STATS
    SidebarItemId.UTIL_SERVERS -> DesktopDestination.SERVERS
    SidebarItemId.UTIL_SETTINGS -> DesktopDestination.SETTINGS
    else -> null
}

/**
 * Clean hairline-divided segmented selector matching the Editorial Folio aesthetic:
 * transparent resting surface, crisp 0.5dp hairlines between equal-width segments,
 * and a soft accent wash on the active option (zero heavy pill containers).
 */
@Composable
fun <T> CleanSegmentedTray(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val compactText = options.size >= 5
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        options.forEachIndexed { idx, option ->
            val active = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(option) }
                    .padding(
                        horizontal = when {
                            compactText -> 4.dp
                            options.size >= 4 -> 6.dp
                            else -> 10.dp
                        },
                        vertical = 9.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(option),
                    style = if (compactText) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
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

/**
 * Interactive vertical border that lets users resize adjacent left or right panels by dragging
 * with the mouse. Shows a horizontal resize cursor on hover and highlights cleanly while dragged.
 *
 * @param dragDirection +1f for a left-side panel (dragging right widens it), -1f for a right-side panel (dragging left widens it).
 */
@Composable
fun ResizablePanelDivider(
    currentWidthDp: Float,
    minWidthDp: Float,
    maxWidthDp: Float,
    dragDirection: Float,
    onWidthPreview: (Float) -> Unit,
    onWidthCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val latestWidth by rememberUpdatedState(currentWidthDp)
    val latestPreview by rememberUpdatedState(onWidthPreview)
    val latestCommit by rememberUpdatedState(onWidthCommit)
    val resizeCursor = remember { PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)) }

    Box(
        modifier = modifier
            .width(5.dp)
            .fillMaxHeight()
            .hoverable(interactionSource)
            .pointerHoverIcon(resizeCursor)
            .pointerInput(minWidthDp, maxWidthDp, dragDirection, density) {
                var liveWidth = latestWidth
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        liveWidth = latestWidth
                    },
                    onHorizontalDrag = { change, dragAmountPx ->
                        change.consume()
                        val deltaDp = (dragAmountPx / density) * dragDirection
                        liveWidth = (liveWidth + deltaDp).coerceIn(minWidthDp, maxWidthDp)
                        latestPreview(liveWidth)
                    },
                    onDragEnd = {
                        dragging = false
                        latestCommit(liveWidth.roundToInt().coerceIn(minWidthDp.roundToInt(), maxWidthDp.roundToInt()))
                    },
                    onDragCancel = {
                        dragging = false
                        latestCommit(liveWidth.roundToInt().coerceIn(minWidthDp.roundToInt(), maxWidthDp.roundToInt()))
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(if (dragging || hovered) 2.dp else 1.dp)
                .fillMaxHeight()
                .background(
                    when {
                        dragging -> Ink.Accent
                        hovered -> Ink.Accent.copy(alpha = 0.65f)
                        else -> Ink.Line
                    },
                ),
        )
    }
}

/** Static divider matching [ResizablePanelDivider]'s 5.dp footprint so collapsing/expanding never shifts content. */
@Composable
fun StaticPanelDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.width(5.dp).fillMaxHeight(),
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Ink.Line))
    }
}

/**
 * Consistent full-width workspace header bar used across every desktop screen (Books, Manga,
 * Browse, Updates, History, Servers, Settings). Sits above any split right-hand inspector so
 * opening/closing detail or filter panels never shifts the title, search bar, or tabs.
 */
@Composable
fun DesktopWorkspaceHeader(
    title: String,
    leadingContent: (@Composable RowScope.() -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().background(Ink.Background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 18.dp)
                .height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
                    color = Ink.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                leadingContent?.invoke(this)
            }
            if (trailingContent != null) {
                Spacer(Modifier.width(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    trailingContent()
                }
            }
        }
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
    }
}

/**
 * Sleek desktop-native search field (crisp 9dp corners — no bloated full-capsule pill).
 * When [onSubmit] is provided, the submit action sits cleanly inside the right edge separated
 * by a subtle hairline divider rather than a nested pill-inside-a-pill.
 */
@Composable
fun DesktopSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector = Symbols.Search,
    onSubmit: (() -> Unit)? = null,
    submitEnabled: Boolean = value.isNotBlank(),
    submitBusy: Boolean = false,
    submitLabel: String? = null,
    submitIcon: ImageVector? = null,
    submitHighlighted: Boolean = false,
    onClear: (() -> Unit)? = null,
) {
    val canSubmit = onSubmit != null && submitEnabled && !submitBusy
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(Ink.Surface)
            .border(0.75.dp, Ink.Line.copy(alpha = 0.7f), RoundedCornerShape(9.dp))
            .padding(start = 12.dp, end = if (onSubmit != null) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(leadingIcon, null, tint = Ink.Muted, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(9.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Ink.Accent),
            keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
            keyboardActions = KeyboardActions(
                onSearch = {
                    if (canSubmit) onSubmit?.invoke()
                },
                onDone = {
                    if (canSubmit) onSubmit?.invoke()
                },
            ),
            modifier = Modifier
                .weight(1f)
                .onPreviewKeyEvent { ev ->
                    if (onSubmit == null || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val isEnter = ev.key == Key.Enter || ev.key == Key.NumPadEnter
                    val isPlainTab = ev.key == Key.Tab && !ev.isShiftPressed && !ev.isCtrlPressed && !ev.isAltPressed
                    when {
                        isEnter -> {
                            if (canSubmit) onSubmit()
                            true
                        }
                        isPlainTab && value.isNotBlank() -> {
                            if (canSubmit) onSubmit()
                            true
                        }
                        else -> false
                    }
                },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = {
                    onValueChange("")
                    onClear?.invoke()
                },
                modifier = Modifier.size(26.dp),
            ) {
                Icon(Symbols.Cancel, t("Clear", "Borrar"), tint = Ink.Muted, modifier = Modifier.size(15.dp))
            }
        }
        if (onSubmit != null) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(18.dp)
                    .background(Ink.Line.copy(alpha = 0.7f)),
            )
            val activeFg = when {
                submitBusy || submitHighlighted || canSubmit -> Ink.Accent
                else -> Ink.Muted.copy(alpha = 0.65f)
            }
            Row(
                modifier = Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .then(
                        if (canSubmit) {
                            Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(onClick = onSubmit)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                if (submitBusy) {
                    CircularProgressIndicator(
                        strokeWidth = 1.8.dp,
                        color = activeFg,
                        modifier = Modifier.size(14.dp),
                    )
                } else {
                    if (submitIcon != null) {
                        Icon(submitIcon, null, tint = activeFg, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        text = submitLabel ?: t("Search", "Buscar"),
                        style = MaterialTheme.typography.labelMedium,
                        color = activeFg,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

data class DesktopUnderlineTab(
    val key: String,
    val label: String,
    val count: Int? = null,
    val countTint: Color? = null,
)

/**
 * Shared editorial underline tab bar for Desktop workspaces (shelves, browse sections,
 * release sources, stats filters, servers) — clean typography + accent underline, zero pills.
 */
@Composable
fun DesktopUnderlineTabBar(
    tabs: List<DesktopUnderlineTab>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    tabSpacing: androidx.compose.ui.unit.Dp = 20.dp,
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
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .onSizeChanged { viewportWidthPx = it.width }
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(tabSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val selected = tab.key == selectedKey
                Column(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            val left = coords.positionInParent().x.toInt()
                            val right = left + coords.size.width
                            val next = left to right
                            if (tabBounds[tab.key] != next) tabBounds[tab.key] = next
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onSelect(tab.key) }
                        .padding(top = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) Ink.Accent else Ink.Muted,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (tab.count != null) {
                            Text(
                                text = tab.count.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (tab.countTint != null) FontWeight.SemiBold else FontWeight.Normal,
                                color = tab.countTint ?: if (selected) Ink.Accent.copy(alpha = 0.85f) else Ink.Muted.copy(alpha = 0.7f),
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(if (selected) Ink.Accent else Color.Transparent),
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
        }
    }
}

/** Flush cover corner tag docked cleanly into the cover edge (zero floating pill gap). */
@Composable
fun DesktopCoverCornerTag(
    shape: androidx.compose.ui.graphics.Shape,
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

/** Compact borderless dropdown trigger for consolidated desktop filter bars. */
@Composable
fun DesktopInlineDropdownTrigger(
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
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onExpand)
                .padding(end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                color = if (active) Ink.Accent else Ink.Muted,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp),
            )
            Icon(
                imageVector = Symbols.Down,
                contentDescription = null,
                tint = if (active) Ink.Accent else Ink.Muted,
                modifier = Modifier.size(13.dp),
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

/** Clean Android-style flat section heading (no boxed card wrapper). */
@Composable
fun DesktopSectionLabel(text: String, topPadding: androidx.compose.ui.unit.Dp = 24.dp) {
    Text(
        text = text,
        color = Ink.Muted,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = topPadding, bottom = 10.dp),
    )
}

/**
 * High-craft editorial underline text input matching Android's `EditorialFormField`:
 * quiet label above, clean placeholder, built-in password toggle, and an animated bottom ink rule.
 */
@Composable
fun DesktopEditorialFormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    password: Boolean = false,
    enabled: Boolean = true,
    isError: Boolean = false,
    onSubmit: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    var revealed by remember(password) { mutableStateOf(false) }
    val labelColor by animateColorAsState(
        targetValue = when {
            isError -> Ink.Error
            focused -> Ink.Accent
            else -> Ink.Muted
        },
        animationSpec = tween(140),
        label = "desktopFieldLabelColor",
    )
    val ruleColor by animateColorAsState(
        targetValue = when {
            isError -> Ink.Error
            focused -> Ink.Accent
            else -> Ink.Line.copy(alpha = 0.72f)
        },
        animationSpec = tween(140),
        label = "desktopFieldRuleColor",
    )
    val ruleHeight by animateDpAsState(
        targetValue = if (focused || isError) 1.5.dp else 0.85.dp,
        animationSpec = tween(140),
        label = "desktopFieldRuleHeight",
    )

    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            letterSpacing = 0.35.sp,
        )
        Spacer(Modifier.height(3.dp))
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = if (enabled) Ink.Text else Ink.Muted,
                ),
                cursorBrush = SolidColor(Ink.Accent),
                visualTransformation = if (password && !revealed) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onDone = { onSubmit?.invoke() }),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 7.dp)
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { ev ->
                        if (onSubmit != null && ev.type == KeyEventType.KeyDown &&
                            (ev.key == Key.Enter || ev.key == Key.NumPadEnter)
                        ) {
                            onSubmit()
                            true
                        } else false
                    },
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.Muted.copy(alpha = 0.45f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            when {
                trailing != null -> trailing()
                password -> {
                    IconButton(
                        onClick = { revealed = !revealed },
                        enabled = enabled,
                        modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            imageVector = if (revealed) Symbols.EyeOff else Symbols.Eye,
                            contentDescription = if (revealed) t("Hide secret", "Ocultar clave") else t("Show secret", "Mostrar clave"),
                            tint = Ink.Muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ruleHeight)
                .background(ruleColor),
        )
    }
}

/**
 * Consistent service connection action row matching Android:
 * Primary Connect / Save action ALWAYS first, quiet containerless Test connection ALWAYS second.
 */
@Composable
fun DesktopConnectionActions(
    primaryLabel: String,
    enabled: Boolean,
    busy: Boolean,
    onPrimary: () -> Unit,
    onTestConnection: (() -> Unit)? = null,
    secondaryDestructiveLabel: String? = null,
    onSecondaryDestructive: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            onClick = onPrimary,
            enabled = enabled && !busy,
            shape = RoundedCornerShape(8.dp),
            color = if (enabled && !busy) Ink.Accent else Ink.Raised,
            contentColor = if (enabled && !busy) Ink.OnAccent else Ink.Muted,
            border = if (enabled && !busy) null else BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.55f)),
            modifier = Modifier
                .height(40.dp)
                .pointerHoverIcon(if (enabled && !busy) PointerIcon.Hand else PointerIcon.Default),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = if (enabled) Ink.OnAccent else Ink.Accent,
                    )
                } else {
                    Text(
                        text = primaryLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(Symbols.Forward, null, Modifier.size(15.dp))
                }
            }
        }

        if (onTestConnection != null) {
            val testInteraction = remember { MutableInteractionSource() }
            val testHovered by testInteraction.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .hoverable(testInteraction)
                    .background(if (testHovered && enabled && !busy) Ink.Raised.copy(alpha = 0.65f) else Color.Transparent)
                    .pointerHoverIcon(if (enabled && !busy) PointerIcon.Hand else PointerIcon.Default)
                    .clickable(enabled = enabled && !busy, onClick = onTestConnection)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = t("Test connection", "Probar conexión"),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled && !busy) Ink.Text.copy(alpha = 0.88f) else Ink.Muted.copy(alpha = 0.5f),
                )
            }
        }

        Spacer(Modifier.weight(1f))

        if (secondaryDestructiveLabel != null && onSecondaryDestructive != null) {
            Text(
                text = secondaryDestructiveLabel,
                style = MaterialTheme.typography.labelLarge,
                color = Ink.Error,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(enabled = !busy, onClick = onSecondaryDestructive)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * Calm, clutter-free empty state matching Android's `EditorialEmptyState`:
 * serif headline, centered quiet guidance text, and zero button containers.
 */
@Composable
fun DesktopEditorialEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    subtleLinkText: String? = null,
    onSubtleLinkClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.widthIn(max = 420.dp).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = Ink.Text,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.Muted,
            textAlign = TextAlign.Center,
        )
        if (!subtleLinkText.isNullOrBlank() && onSubtleLinkClick != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = subtleLinkText,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Accent.copy(alpha = 0.88f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onSubtleLinkClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** Clean Android-style flat full-width action row (no border pill around each row). */
@Composable
fun DesktopActionRow(
    label: String,
    icon: ImageVector,
    subtitle: String? = null,
    tint: Color = Ink.Text,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (tint == Ink.Error) Ink.Error else Ink.Muted, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = tint, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Configurable Left Column holding all top-bar and bottom-bar navigation & action buttons
 * in the exact names and default order of the Android app.
 */
@Composable
fun ConfigurableLeftColumn(
    preferences: DesktopAppPreferences,
    destination: DesktopDestination,
    badges: LeftColumnBadges,
    activeServerLabel: String,
    widthDpOverride: Float? = null,
    onSwitchMode: (AppMode) -> Unit,
    onSelectDestination: (DesktopDestination) -> Unit,
    onTriggerAction: (SidebarItemId) -> Unit,
    onToggleCollapsed: () -> Unit,
    onOpenCustomizer: () -> Unit,
    onResetPanelSizes: () -> Unit = {},
) {
    val compact = preferences.sidebarCollapsed
    val columnWidth = if (compact) 68.dp else (widthDpOverride ?: preferences.effectiveLeftSidebarWidthDp.toFloat()).dp
    val appMode = preferences.appMode

    val visibleItems = remember(preferences.sidebarItems, appMode) {
        normalizeSidebarItems(preferences.sidebarItems).filter { cfg ->
            if (!cfg.visible) return@filter false
            when (appMode) {
                AppMode.BOOKS -> !cfg.id.mangaOnly
                AppMode.MANGA -> !cfg.id.booksOnly
            }
        }
    }

    val bySection = remember(visibleItems) {
        SidebarSection.entries.mapNotNull { sec ->
            val items = visibleItems.filter { it.id.section == sec }
            if (items.isEmpty()) null else sec to items
        }
    }

    Surface(
        color = Ink.Surface,
        modifier = Modifier
            .width(columnWidth)
            .fillMaxHeight(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 14.dp),
        ) {
            // Brand header + Collapse toggle — fixed (x = 19.dp, y = 18.dp) Dandelion icon so it never jumps on toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .padding(start = 19.dp, end = if (compact) 19.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val toggleTip = if (compact) t("Expand sidebar", "Expandir barra lateral") else t("Collapse sidebar", "Contraer barra lateral")
                @OptIn(ExperimentalFoundationApi::class)
                TooltipArea(
                    tooltip = {
                        Surface(
                            color = Ink.Raised,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.5.dp, Ink.Line),
                            shadowElevation = 4.dp,
                        ) {
                            Text(
                                text = toggleTip,
                                style = MaterialTheme.typography.labelSmall,
                                color = Ink.Text,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    },
                    delayMillis = 350,
                ) {
                    DandelionBrandMark(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onToggleCollapsed),
                    )
                }
                if (!compact) {
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Dandelion",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = activeServerLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onToggleCollapsed, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Back, t("Collapse sidebar", "Contraer barra lateral"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Flat Books / Manga mode switcher — stacked vertically in compact icon rail, side-by-side when expanded
            if (compact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Background)
                        .padding(3.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppMode.entries.forEach { m ->
                        val active = m == appMode
                        val label = m.localizedLabel()
                        @OptIn(ExperimentalFoundationApi::class)
                        TooltipArea(
                            tooltip = {
                                Surface(
                                    color = Ink.Raised,
                                    shape = RoundedCornerShape(6.dp),
                                    border = BorderStroke(0.5.dp, Ink.Line),
                                    shadowElevation = 4.dp,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Ink.Text,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                }
                            },
                            delayMillis = 350,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { onSwitchMode(m) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (m == AppMode.MANGA) {
                                    DesktopMangaModeIcon(
                                        localMode = preferences.mangaLocalMode,
                                        tint = if (active) Ink.Accent else Ink.Muted,
                                        size = 16.dp,
                                        contentDescription = label,
                                        badgeRingColor = Ink.Background,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Symbols.Book,
                                        contentDescription = label,
                                        tint = if (active) Ink.Accent else Ink.Muted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Background)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppMode.entries.forEach { m ->
                        val active = m == appMode
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { onSwitchMode(m) },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (m == AppMode.MANGA) {
                                DesktopMangaModeIcon(
                                    localMode = preferences.mangaLocalMode,
                                    tint = if (active) Ink.Accent else Ink.Muted,
                                    size = 15.dp,
                                    badgeRingColor = Ink.Background,
                                )
                            } else {
                                Icon(
                                    imageVector = Symbols.Book,
                                    contentDescription = null,
                                    tint = if (active) Ink.Accent else Ink.Muted,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = m.localizedLabel(),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Ink.Accent else Ink.Muted,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Configurable sections & buttons — fixed icon x = 25.dp (center 34.dp) and identical vertical offsets in both states
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                bySection.forEachIndexed { secIdx, (section, items) ->
                    if (secIdx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 14.dp),
                            color = Ink.Line.copy(alpha = 0.55f),
                            thickness = 0.5.dp,
                        )
                    }
                    val lang = LocalAppLanguage.current
                    if (preferences.sidebarShowSectionLabels) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(20.dp)
                                .padding(start = 25.dp, end = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (!compact) {
                                Text(
                                    text = SharedLabels.desktopSidebarSection(section.name, lang),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Ink.Muted.copy(alpha = 0.75f),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    for (cfg in items) {
                        val navDest = sidebarDestinationFor(cfg.id)
                        val isSelected = navDest != null && navDest == destination
                        val isToggleActive = when (cfg.id) {
                            SidebarItemId.ACTION_FILTERS -> badges.activeFilters
                            SidebarItemId.ACTION_INCOGNITO -> badges.incognito
                            SidebarItemId.ACTION_SYNC -> badges.syncing
                            else -> false
                        }
                        val badgeText = if (!preferences.sidebarShowBadges) null else when (cfg.id) {
                            SidebarItemId.NAV_BOOKS_LIBRARY -> badges.booksTotal.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_BOOKS_READING -> badges.booksReading.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_BOOKS_BROWSE -> badges.booksBrowseActive.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_BOOKS_DOWNLOADED -> badges.booksDownloaded.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_MANGA_LIBRARY -> badges.mangaTotal.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_MANGA_UPDATES -> badges.mangaUnreadUpdates.takeIf { it > 0 }?.toString()
                            SidebarItemId.NAV_MANGA_DOWNLOADED -> badges.mangaDownloaded.takeIf { it > 0 }?.toString()
                            SidebarItemId.ACTION_INCOGNITO -> if (badges.incognito) tr("On", "Act.", lang) else null
                            SidebarItemId.ACTION_SYNC -> if (badges.syncing) "…" else null
                            else -> null
                        }
                        val accentHighlight = isSelected || isToggleActive

                        LeftColumnButton(
                            icon = sidebarIconFor(cfg.id),
                            label = SharedLabels.desktopSidebarItem(cfg.id.name, lang),
                            compact = compact,
                            selected = isSelected,
                            activeHighlight = accentHighlight,
                            warmAccent = cfg.id == SidebarItemId.ACTION_INCOGNITO && badges.incognito,
                            mangaBadgeLocalMode = if (cfg.id == SidebarItemId.NAV_MANGA_LIBRARY) preferences.mangaLocalMode else null,
                            badge = badgeText,
                            onClick = {
                                if (navDest != null) onSelectDestination(navDest)
                                else onTriggerAction(cfg.id)
                            },
                        )
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp, horizontal = 14.dp),
                color = Ink.Line.copy(alpha = 0.55f),
                thickness = 0.5.dp,
            )

            // Clean flat footer controls (no bordered pill box)
            if (compact) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    LeftColumnButton(Symbols.Edit, t("Customize column", "Personalizar columna"), true, false, false, onClick = onOpenCustomizer)
                    LeftColumnButton(
                        icon = Symbols.Restart,
                        label = t("Reset panel sizes", "Restablecer tamaños"),
                        compact = true,
                        selected = false,
                        activeHighlight = preferences.hasCustomPanelSizes,
                        onClick = onResetPanelSizes,
                    )
                    LeftColumnButton(Symbols.Forward, t("Expand column", "Expandir columna"), true, false, false, onClick = onToggleCollapsed)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        LeftColumnButton(
                            icon = Symbols.Edit,
                            label = t("Customize column", "Personalizar columna"),
                            compact = false,
                            selected = false,
                            activeHighlight = false,
                            endOuterPadding = 0.dp,
                            onClick = onOpenCustomizer,
                        )
                    }
                    val resetLabel = t("Reset panel sizes", "Restablecer tamaños de paneles")
                    @OptIn(ExperimentalFoundationApi::class)
                    TooltipArea(
                        tooltip = {
                            Surface(
                                color = Ink.Raised,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(0.5.dp, Ink.Line),
                                shadowElevation = 4.dp,
                            ) {
                                Text(
                                    text = resetLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Ink.Text,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                )
                            }
                        },
                        delayMillis = 350,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (preferences.hasCustomPanelSizes) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(onClick = onResetPanelSizes),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Symbols.Restart,
                                contentDescription = resetLabel,
                                tint = if (preferences.hasCustomPanelSizes) Ink.Accent else Ink.Muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LeftColumnButton(
    icon: ImageVector,
    label: String,
    compact: Boolean,
    selected: Boolean,
    activeHighlight: Boolean,
    warmAccent: Boolean = false,
    mangaBadgeLocalMode: Boolean? = null,
    badge: String? = null,
    endOuterPadding: androidx.compose.ui.unit.Dp = 8.dp,
    onClick: () -> Unit,
) {
    val bg = when {
        selected -> Ink.Accent.copy(alpha = 0.13f)
        activeHighlight -> Ink.Raised.copy(alpha = 0.5f)
        else -> Color.Transparent
    }
    val tint = when {
        warmAccent -> Ink.Warm
        activeHighlight -> Ink.Accent
        else -> Ink.Muted
    }
    val textColor = when {
        warmAccent -> Ink.Warm
        selected -> Ink.Accent
        activeHighlight -> Ink.Accent
        else -> Ink.Text.copy(alpha = 0.88f)
    }

    if (compact) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(38.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (mangaBadgeLocalMode != null) {
                DesktopMangaModeIcon(localMode = mangaBadgeLocalMode, tint = tint, size = 18.dp, contentDescription = label, badgeRingColor = Ink.Surface)
            } else {
                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
            }
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 7.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (warmAccent) Ink.Warm else Ink.Accent),
                )
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = endOuterPadding)
                .height(38.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onClick)
                .padding(start = 17.dp, end = if (badge != null) 10.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (mangaBadgeLocalMode != null) {
                DesktopMangaModeIcon(localMode = mangaBadgeLocalMode, tint = tint, size = 18.dp, badgeRingColor = Ink.Surface)
            } else {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = textColor,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (badge != null) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (warmAccent) Ink.Warm else if (selected) Ink.Accent else Ink.Muted,
                )
            }
        }
    }
}

/**
 * Clean flat Left Column Customizer dialog matching Android's quiet Sheets aesthetic
 * (segmented width tray, flat switches, hairline-separated list — no pill clutter).
 */
@Composable
fun LeftColumnCustomizerDialog(
    preferences: DesktopAppPreferences,
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    val items = remember(preferences.sidebarItems) { normalizeSidebarItems(preferences.sidebarItems) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Ink.Surface,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.width(520.dp).heightIn(max = 620.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
            ) {
                val lang = LocalAppLanguage.current
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(t("Customize left column", "Personalizar columna izquierda"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            t(
                                "Choose width, visibility, and order of navigation and action buttons.",
                                "Elige el ancho, la visibilidad y el orden de los botones de navegación y acción.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Clean segmented tray — no outlined pills
                val widthChoices = listOf("COMPACT", "STANDARD", "WIDE", "RAIL")
                val selectedWidth = if (preferences.sidebarCollapsed) "RAIL" else preferences.sidebarWidthPreset.name
                CleanSegmentedTray(
                    options = widthChoices,
                    selected = selectedWidth,
                    labelOf = { key ->
                        if (key == "RAIL") tr("Icon Rail", "Barra iconos", lang)
                        else SharedLabels.desktopSidebarWidth(key, lang)
                    },
                    onSelect = { choice ->
                        if (choice == "RAIL") {
                            onUpdatePreferences { it.copy(sidebarCollapsed = true) }
                        } else {
                            val preset = SidebarWidthPreset.entries.first { it.name == choice }
                            onUpdatePreferences { it.copy(sidebarCollapsed = false, sidebarWidthPreset = preset, leftSidebarWidthDp = null) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text(t("Section labels", "Etiquetas de sección"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = preferences.sidebarShowSectionLabels,
                            onCheckedChange = { v -> onUpdatePreferences { it.copy(sidebarShowSectionLabels = v) } },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text(t("Count badges", "Insignias de conteo"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = preferences.sidebarShowBadges,
                            onCheckedChange = { v -> onUpdatePreferences { it.copy(sidebarShowBadges = v) } },
                        )
                    }
                }

                DesktopSectionLabel(t("Buttons & order", "Botones y orden"), topPadding = 16.dp)

                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false).heightIn(max = 310.dp),
                ) {
                    itemsIndexed(items, key = { _, it -> it.id.name }) { idx, cfg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                sidebarIconFor(cfg.id),
                                contentDescription = null,
                                tint = if (cfg.visible) Ink.Accent else Ink.Muted.copy(alpha = 0.4f),
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    SharedLabels.desktopSidebarItem(cfg.id.name, lang),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (cfg.visible) Ink.Text else Ink.Muted,
                                )
                                val sectionLabel = SharedLabels.desktopSidebarSection(cfg.id.section.name, lang)
                                val scopeTag = when {
                                    cfg.id.booksOnly -> "$sectionLabel · ${tr("Books", "Libros", lang)}"
                                    cfg.id.mangaOnly -> "$sectionLabel · ${tr("Manga", "Manga", lang)}"
                                    else -> "$sectionLabel · ${tr("Both modes", "Ambos modos", lang)}"
                                }
                                Text(scopeTag, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                            }
                            IconButton(
                                onClick = {
                                    if (idx > 0) {
                                        val next = items.toMutableList()
                                        val moved = next.removeAt(idx)
                                        next.add(idx - 1, moved)
                                        onUpdatePreferences { it.copy(sidebarItems = next) }
                                    }
                                },
                                enabled = idx > 0,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Symbols.Up, t("Move up", "Subir"), tint = if (idx > 0) Ink.Text else Ink.Muted.copy(alpha = 0.25f), modifier = Modifier.size(15.dp))
                            }
                            IconButton(
                                onClick = {
                                    if (idx < items.lastIndex) {
                                        val next = items.toMutableList()
                                        val moved = next.removeAt(idx)
                                        next.add(idx + 1, moved)
                                        onUpdatePreferences { it.copy(sidebarItems = next) }
                                    }
                                },
                                enabled = idx < items.lastIndex,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Symbols.Down, t("Move down", "Bajar"), tint = if (idx < items.lastIndex) Ink.Text else Ink.Muted.copy(alpha = 0.25f), modifier = Modifier.size(15.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Switch(
                                checked = cfg.visible,
                                onCheckedChange = { checked ->
                                    val next = items.map { if (it.id == cfg.id) it.copy(visible = checked) else it }
                                    onUpdatePreferences { it.copy(sidebarItems = next) }
                                },
                            )
                        }
                        if (idx < items.lastIndex) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            onUpdatePreferences {
                                it.withDefaultPanelSizes().copy(
                                    sidebarCollapsed = false,
                                    sidebarShowSectionLabels = true,
                                    sidebarShowBadges = true,
                                    sidebarItems = defaultSidebarItems(),
                                )
                            }
                        },
                    ) {
                        Text(t("Reset defaults", "Restablecer valores"))
                    }
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    ) {
                        Text(t("Done", "Listo"))
                    }
                }
            }
        }
    }
}
