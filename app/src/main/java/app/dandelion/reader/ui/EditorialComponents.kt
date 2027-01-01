package app.dandelion.reader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.R
import app.dandelion.reader.i18n.t
import app.dandelion.reader.network.RouteDraft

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
 * Uniform hairline-divided segmented selector (zero heavy pill containers or uneven rows).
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
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        options.forEachIndexed { idx, option ->
            val active = option == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 42.dp)
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(option) }
                    .semantics { this.selected = active }
                    .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = 9.dp),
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
            if (idx < options.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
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

/**
 * High-craft editorial underline text input: clean label above, generous typography,
 * built-in password reveal toggle, and an animated bottom ink rule (zero bulky M3 border boxes).
 */
@Composable
fun EditorialFormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    password: Boolean = false,
    enabled: Boolean = true,
    isError: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
    onSubmit: () -> Unit = {},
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
        label = "editorialFieldLabelColor",
    )
    val ruleColor by animateColorAsState(
        targetValue = when {
            isError -> Ink.Error
            focused -> Ink.Accent
            else -> Ink.Line.copy(alpha = 0.72f)
        },
        animationSpec = tween(140),
        label = "editorialFieldRuleColor",
    )
    val ruleHeight by animateDpAsState(
        targetValue = if (focused || isError) 1.5.dp else 0.85.dp,
        animationSpec = tween(140),
        label = "editorialFieldRuleHeight",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            letterSpacing = 0.4.sp,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = if (enabled) Ink.Text else Ink.Muted,
                ),
                cursorBrush = SolidColor(Ink.Accent),
                visualTransformation = if (password && !revealed) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = imeAction,
                    capitalization = capitalization,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .onFocusChanged { focused = it.isFocused },
                decorationBox = { inner ->
                    Box(contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = Ink.Muted.copy(alpha = 0.46f),
                                maxLines = if (singleLine) 1 else 2,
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
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (revealed) Symbols.EyeOff else Symbols.Eye,
                            contentDescription = if (revealed) t("Hide secret", "Ocultar clave") else t("Show secret", "Mostrar clave"),
                            modifier = Modifier.size(18.dp),
                            tint = Ink.Muted,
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
 * Unified editorial header used by every service connection screen (Calibre-Web, Shelfmark, Suwayomi)
 * so spacing, hierarchy, and back navigation stay identical across all services.
 */
@Composable
fun EditorialServiceHeader(
    eyebrow: String,
    title: String,
    subtitle: String,
    canGoBack: Boolean,
    onBack: () -> Unit,
    trailingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canGoBack) {
                IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) {
                    Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text)
                }
            } else {
                Spacer(Modifier.height(16.dp))
            }
            Spacer(Modifier.weight(1f))
            trailingActions?.invoke(this)
        }
        Spacer(Modifier.height(8.dp))
        Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(56.dp))
        Spacer(Modifier.height(14.dp))
        Text(
            text = eyebrow,
            style = MaterialTheme.typography.labelSmall,
            letterSpacing = 2.sp,
            color = Ink.Accent,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            color = Ink.Text,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.Muted,
        )
        Spacer(Modifier.height(22.dp))
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
        Spacer(Modifier.height(22.dp))
    }
}

/**
 * Shared route input list for Calibre-Web, Shelfmark, and Suwayomi connection forms.
 * Guarantees identical LAN `http://` quick-action, HTTP trust warning, and backup route behavior.
 */
@Composable
fun EditorialRouteFields(
    routes: List<RouteDraft>,
    onRoutesChange: (List<RouteDraft>) -> Unit,
    urlPlaceholder: String,
    httpWarningSubtitle: String,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        routes.forEachIndexed { index, draft ->
            Column {
                EditorialFormField(
                    value = draft.address,
                    onValueChange = { updated ->
                        onRoutesChange(routes.toMutableList().also { list -> list[index] = list[index].copy(address = updated) })
                    },
                    label = if (index == 0) t("Server URL", "URL del servidor") else t("Backup route ${index + 1}", "Ruta alternativa ${index + 1}"),
                    placeholder = urlPlaceholder,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                    enabled = enabled,
                    trailing = if (index > 0) {
                        {
                            IconButton(
                                onClick = { onRoutesChange(routes.filterIndexed { i, _ -> i != index }) },
                                enabled = enabled,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Symbols.Close, t("Remove route", "Quitar ruta"), Modifier.size(17.dp), tint = Ink.Muted)
                            }
                        }
                    } else null,
                )
                if (looksLikeBareLanAddress(draft.address)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = t("Defaults to HTTPS. Using local HTTP?", "Usa HTTPS por defecto. ¿Usas HTTP local?"),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                        )
                        Text(
                            text = t("Use http://", "Usar http://"),
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = enabled) {
                                    onRoutesChange(
                                        routes.toMutableList().also { list ->
                                            list[index] = list[index].copy(address = "http://${draft.address.trim()}")
                                        },
                                    )
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (draft.address.trim().startsWith("http://", ignoreCase = true)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(
                                value = draft.allowHttp,
                                enabled = enabled,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    onRoutesChange(routes.toMutableList().also { list -> list[index] = list[index].copy(allowHttp = checked) })
                                },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = draft.allowHttp,
                            onCheckedChange = null,
                            enabled = enabled,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Column {
                            Text(t("Trust this HTTP server", "Confiar en este servidor HTTP"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                            Text(httpWarningSubtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        }
                    }
                }
            }
        }
    }

    if (routes.size < 5) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = enabled) { onRoutesChange(routes + RouteDraft("", false)) }
                .padding(vertical = 6.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Symbols.Add, null, Modifier.size(15.dp), tint = Ink.Accent)
            Text(
                text = t("Add backup route (LAN, Tailscale…)", "Añadir ruta alternativa (LAN, Tailscale…)"),
                style = MaterialTheme.typography.labelMedium,
                color = Ink.Accent,
            )
        }
    }
}

/**
 * Consistent service connection action block:
 * Primary Connect / Save action ALWAYS first, quiet containerless Test connection ALWAYS second.
 */
@Composable
fun EditorialConnectionActions(
    primaryLabel: String,
    enabled: Boolean,
    busy: Boolean,
    onPrimary: () -> Unit,
    onTestConnection: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = onPrimary,
            enabled = enabled && !busy,
            shape = RoundedCornerShape(10.dp),
            color = if (enabled && !busy) Ink.Accent else Ink.Raised,
            contentColor = if (enabled && !busy) Ink.OnAccent else Ink.Muted,
            border = if (enabled && !busy) null else BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.55f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = if (enabled) Ink.OnAccent else Ink.Accent,
                    )
                } else {
                    Text(
                        text = primaryLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(Symbols.Forward, null, Modifier.size(16.dp))
                }
            }
        }

        if (onTestConnection != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled && !busy, onClick = onTestConnection)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = t("Test connection", "Probar conexión"),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled && !busy) Ink.Text.copy(alpha = 0.86f) else Ink.Muted.copy(alpha = 0.5f),
                )
            }
        }
    }
}

/**
 * Calm, clutter-free empty state for unconfigured or empty screens:
 * serif headline, subtle centered guidance text, and zero bulky button clutter.
 */
@Composable
fun EditorialEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    subtleLinkText: String? = null,
    onSubtleLinkClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 56.dp),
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
            modifier = Modifier.widthIn(max = 320.dp),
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
                    .clickable(onClick = onSubtleLinkClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}
