package app.dandelion.reader.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
    SidebarItemId.ACTION_FILTERS -> Symbols.Filter
    SidebarItemId.ACTION_INCOGNITO -> Symbols.Incognito
    SidebarItemId.ACTION_OPEN_DOWNLOADS -> Symbols.Export
    SidebarItemId.UTIL_STATS -> Symbols.History
    SidebarItemId.UTIL_SERVERS -> Symbols.Server
    SidebarItemId.UTIL_SETTINGS -> Symbols.Settings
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
 * Clean flat segmented control tray matching Android's ModePicker / AppThemePicker style
 * (no heavy outlined pill chips).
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
    Row(
        modifier = modifier
            .background(Ink.Raised, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { option ->
            val active = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { onSelect(option) }
                    .padding(horizontal = if (compactText) 4.dp else 10.dp, vertical = 7.dp),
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
 * Sleek desktop-native rounded search bar (pill-rounded, compact 40dp height, clean BasicTextField).
 * When [onSubmit] is provided, the search button is integrated directly inside the bar as a single
 * unified pill, and pressing Enter or Tab submits the search immediately.
 */
@Composable
fun DesktopSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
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
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.Surface)
            .border(0.75.dp, Ink.Line.copy(alpha = 0.7f), RoundedCornerShape(20.dp))
            .padding(start = 14.dp, end = if (onSubmit != null) 3.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Search, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(10.dp))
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
            val activeBg = when {
                submitBusy -> Ink.Accent.copy(alpha = 0.22f)
                submitHighlighted -> Ink.Accent.copy(alpha = 0.2f)
                canSubmit -> Ink.Accent
                else -> Ink.Raised
            }
            val activeFg = when {
                submitBusy -> Ink.Accent
                submitHighlighted -> Ink.Accent
                canSubmit -> Ink.OnAccent
                else -> Ink.Muted.copy(alpha = 0.7f)
            }
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .widthIn(min = 84.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(activeBg)
                    .then(
                        if (canSubmit) {
                            Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(onClick = onSubmit)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 12.dp),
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
                .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = 14.dp),
        ) {
            // Brand header + Collapse toggle
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (compact) Arrangement.Center else Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = if (!compact) Modifier.weight(1f) else Modifier,
                ) {
                    DandelionBrandMark(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onToggleCollapsed),
                    )
                    if (!compact) {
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
                    }
                }
                if (!compact) {
                    IconButton(onClick = onToggleCollapsed, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Back, t("Collapse sidebar", "Contraer barra lateral"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Flat Books / Manga mode switcher (no outer border)
            if (compact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Background)
                        .padding(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppMode.entries.forEach { m ->
                        val active = m == appMode
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                .clickable { onSwitchMode(m) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (m == AppMode.BOOKS) Symbols.Book else Symbols.Manga,
                                contentDescription = m.localizedLabel(),
                                tint = if (active) Ink.Accent else Ink.Muted,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Background)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    AppMode.entries.forEach { m ->
                        val active = m == appMode
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                .clickable { onSwitchMode(m) }
                                .padding(vertical = 7.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (m == AppMode.BOOKS) Symbols.Book else Symbols.Manga,
                                contentDescription = null,
                                tint = if (active) Ink.Accent else Ink.Muted,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = m.localizedLabel(),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Ink.Accent else Ink.Muted,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Configurable sections & buttons
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                bySection.forEachIndexed { secIdx, (section, items) ->
                    if (secIdx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                            color = Ink.Line.copy(alpha = 0.55f),
                            thickness = 0.5.dp,
                        )
                    }
                    val lang = LocalAppLanguage.current
                    if (!compact && preferences.sidebarShowSectionLabels) {
                        Text(
                            text = SharedLabels.desktopSidebarSection(section.name, lang),
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted.copy(alpha = 0.75f),
                            modifier = Modifier.padding(start = 10.dp, bottom = 4.dp),
                        )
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
                modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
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
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        LeftColumnButton(
                            icon = Symbols.Edit,
                            label = t("Customize column", "Personalizar columna"),
                            compact = false,
                            selected = false,
                            activeHighlight = false,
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
    badge: String? = null,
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
                .height(40.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(bg)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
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
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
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
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    ) {
                        Text(t("Done", "Listo"))
                    }
                }
            }
        }
    }
}
