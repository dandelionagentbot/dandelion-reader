package app.dandelion.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.SuwayomiServerDownloadStatus
import kotlin.math.roundToInt

enum class MangaDownloadDestination(val label: String, val subtitle: String) {
    LOCAL("This device", "Offline on this device"),
    SERVER("Suwayomi server", "Cached for all devices"),
}

enum class ChapterSelectionPreset(val label: String) {
    NEXT_5_UNREAD("Next 5 unread"),
    NEXT_10_UNREAD("Next 10 unread"),
    ALL_UNREAD("All unread"),
    ALL_READ("All read"),
    ALL("All chapters"),
    RANGE("Custom range"),
    MANUAL("Select chapters"),
}

@Composable
fun MangaDownloadSheet(
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    onDownloadLocal: (List<String>) -> Unit,
    onDownloadServer: (List<String>) -> Unit,
    onDeleteLocal: () -> Unit,
    onDeleteServer: (List<String>) -> Unit,
    dismiss: () -> Unit,
) {
    var destination by rememberSaveable { mutableStateOf(MangaDownloadDestination.LOCAL) }
    var preset by rememberSaveable { mutableStateOf(ChapterSelectionPreset.ALL_UNREAD) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    val chaptersAsc = remember(chapters) {
        sortMangaChaptersAscending(chapters)
    }
    val minNum = remember(chaptersAsc) {
        chaptersAsc.map { it.chapterNumber }.filter { it >= 0f }.minOrNull()
    }
    val maxNum = remember(chaptersAsc) {
        chaptersAsc.map { it.chapterNumber }.filter { it >= 0f }.maxOrNull()
    }
    var rangeStartText by remember(series.id, minNum) {
        mutableStateOf(minNum?.let(::formatRawNumber) ?: "1")
    }
    var rangeEndText by remember(series.id, maxNum) {
        mutableStateOf(maxNum?.let(::formatRawNumber) ?: chaptersAsc.size.coerceAtLeast(1).toString())
    }
    var manualSelected by remember(series.id) {
        mutableStateOf(chaptersAsc.filter { !it.isRead }.map { it.id }.toSet())
    }

    val isAlreadyDownloaded: (MangaChapterEntity) -> Boolean = { ch ->
        if (destination == MangaDownloadDestination.LOCAL) ch.isDownloaded || ch.isDownloadActive
        else ch.serverDownloaded
    }

    val matchingChapters = remember(chaptersAsc, preset, destination, rangeStartText, rangeEndText, manualSelected) {
        val raw = when (preset) {
            ChapterSelectionPreset.NEXT_5_UNREAD -> chaptersAsc.filter { !it.isRead && !isAlreadyDownloaded(it) }.take(5)
            ChapterSelectionPreset.NEXT_10_UNREAD -> chaptersAsc.filter { !it.isRead && !isAlreadyDownloaded(it) }.take(10)
            ChapterSelectionPreset.ALL_UNREAD -> chaptersAsc.filter { !it.isRead && !isAlreadyDownloaded(it) }
            ChapterSelectionPreset.ALL_READ -> chaptersAsc.filter { it.isRead && !isAlreadyDownloaded(it) }
            ChapterSelectionPreset.ALL -> chaptersAsc.filter { !isAlreadyDownloaded(it) }
            ChapterSelectionPreset.RANGE -> {
                val start = rangeStartText.trim().toFloatOrNull()
                val end = rangeEndText.trim().toFloatOrNull()
                if (start == null && end == null) {
                    emptyList()
                } else {
                    val lo = minOf(start ?: Float.NEGATIVE_INFINITY, end ?: Float.POSITIVE_INFINITY)
                    val hi = maxOf(start ?: Float.NEGATIVE_INFINITY, end ?: Float.POSITIVE_INFINITY)
                    chaptersAsc.filterIndexed { index, ch ->
                        val num = if (ch.chapterNumber >= 0f) ch.chapterNumber else (index + 1).toFloat()
                        num in lo..hi && !isAlreadyDownloaded(ch)
                    }
                }
            }
            ChapterSelectionPreset.MANUAL -> chaptersAsc.filter { it.id in manualSelected && !isAlreadyDownloaded(it) }
        }
        raw
    }

    val localDownloadedCount = remember(chapters) { chapters.count { it.isDownloaded } }
    val serverDownloadedIds = remember(chapters) { chapters.filter { it.serverDownloaded }.map { it.id } }

    ReaderSheet(dismiss) {
        Text(
            "Download chapters",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(4.dp))
        val countsLine = buildList {
            add("${chapters.count { !it.isRead }} unread")
            if (localDownloadedCount > 0) add("$localDownloadedCount on device")
            if (serverDownloadedIds.isNotEmpty()) add("${serverDownloadedIds.size} on server")
        }.joinToString(" · ")
        Text(
            "${series.title} · $countsLine",
            color = Ink.Muted,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 14.dp),
        )

        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 26.dp),
        ) {
            item(key = "dest") {
                Column {
                    Text("Save to", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 10.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Ink.Raised, RoundedCornerShape(12.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MangaDownloadDestination.entries.forEach { dest ->
                            val active = dest == destination
                            Surface(
                                onClick = { destination = dest },
                                modifier = Modifier.weight(1f).semantics { selected = active },
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) Ink.Accent.copy(alpha = .16f) else Ink.Raised,
                            ) {
                                Column(
                                    Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Icon(
                                        if (dest == MangaDownloadDestination.LOCAL) Symbols.Download else Symbols.Server,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = if (active) Ink.Accent else Ink.Muted,
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        dest.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) Ink.Accent else Ink.Text,
                                        maxLines = 1,
                                    )
                                    Text(
                                        dest.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Ink.Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    Text("Chapters", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 20.dp, bottom = 10.dp))
                    CompactChipFlowRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 8.dp,
                    ) {
                        ChapterSelectionPreset.entries.forEach { option ->
                            FilterChip(
                                selected = preset == option,
                                onClick = { preset = option },
                                label = { Text(option.label) },
                            )
                        }
                    }

                    if (preset == ChapterSelectionPreset.RANGE) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompactNumberField(
                                label = "From chapter",
                                value = rangeStartText,
                                onValueChange = { rangeStartText = it },
                                modifier = Modifier.weight(1f),
                            )
                            CompactNumberField(
                                label = "To chapter",
                                value = rangeEndText,
                                onValueChange = { rangeEndText = it },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    if (preset == ChapterSelectionPreset.MANUAL) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val newCount = matchingChapters.size
                            Text(
                                if (manualSelected.size == newCount) "$newCount chosen" else "$newCount new · ${manualSelected.size} chosen",
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { manualSelected = chaptersAsc.filter { !it.isRead }.map { it.id }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("Unread", style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { manualSelected = chaptersAsc.map { it.id }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("All", style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { manualSelected = emptySet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("None", style = MaterialTheme.typography.labelMedium) }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }

            if (preset == ChapterSelectionPreset.MANUAL) {
                items(chapters, key = { "pick:${it.id}" }) { ch ->
                    val checked = ch.id in manualSelected
                    val already = isAlreadyDownloaded(ch)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Ink.Raised.copy(alpha = .45f))
                            .toggleable(checked, role = Role.Checkbox) { next ->
                                manualSelected = if (next) manualSelected + ch.id else manualSelected - ch.id
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                ch.name,
                                color = if (ch.isRead) Ink.Muted else Ink.Text,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (already) {
                            Text(
                                if (destination == MangaDownloadDestination.LOCAL) "Saved" else "On server",
                                color = Ink.Accent.copy(alpha = .85f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }

            item(key = "actions") {
                Column {
                    Spacer(Modifier.height(18.dp))
                    val targetIds = matchingChapters.map { it.id }
                    val destLabel = if (destination == MangaDownloadDestination.LOCAL) "to device" else "on server"
                    Button(
                        onClick = {
                            if (destination == MangaDownloadDestination.LOCAL) onDownloadLocal(targetIds)
                            else onDownloadServer(targetIds)
                            dismiss()
                        },
                        enabled = targetIds.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Ink.Accent,
                            contentColor = Ink.OnAccent,
                            disabledContainerColor = Ink.Raised,
                            disabledContentColor = Ink.Muted,
                        ),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    ) {
                        Icon(
                            if (destination == MangaDownloadDestination.LOCAL) Symbols.Download else Symbols.Server,
                            null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (targetIds.isEmpty()) "No chapters to download"
                            else "Download ${targetIds.size} chapter${if (targetIds.size == 1) "" else "s"} $destLabel",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (localDownloadedCount > 0 || serverDownloadedIds.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(top = 18.dp, bottom = 6.dp), color = Ink.Line)
                        if (localDownloadedCount > 0) {
                            ActionRow(
                                label = "Delete device downloads",
                                icon = Symbols.Delete,
                                subtitle = "$localDownloadedCount chapter${if (localDownloadedCount == 1) "" else "s"} saved locally",
                            ) {
                                pendingDelete = "local"
                            }
                        }
                        if (serverDownloadedIds.isNotEmpty()) {
                            ActionRow(
                                label = "Delete server downloads",
                                icon = Symbols.Delete,
                                subtitle = "${serverDownloadedIds.size} chapter${if (serverDownloadedIds.size == 1) "" else "s"} cached on Suwayomi",
                            ) {
                                pendingDelete = "server"
                            }
                        }
                    }
                }
            }
        }
    }

    if (pendingDelete != null) {
        val isServer = pendingDelete == "server"
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(if (isServer) "Delete server downloads?" else "Delete device downloads?") },
            text = {
                Text(
                    if (isServer) "Deletes ${serverDownloadedIds.size} downloaded chapter${if (serverDownloadedIds.size == 1) "" else "s"} for \"${series.title}\" on Suwayomi."
                    else "Removes $localDownloadedCount offline chapter${if (localDownloadedCount == 1) "" else "s"} for \"${series.title}\" from this device.",
                )
            },
            confirmButton = {
                TextButton({
                    pendingDelete = null
                    if (isServer) onDeleteServer(serverDownloadedIds) else onDeleteLocal()
                    dismiss()
                }) { Text("Delete", color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
fun ServerDownloadQueueSheet(
    status: SuwayomiServerDownloadStatus,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onDequeue: (Int) -> Unit,
    dismiss: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }

    ReaderSheet(dismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Server download queue", style = MaterialTheme.typography.headlineMedium)
                Text(
                    when {
                        status.queue.isEmpty() -> if (status.isRunning) "Idle · downloader running" else "Queue is empty"
                        else -> "${status.queue.size} item${if (status.queue.size == 1) "" else "s"} · ${if (status.isRunning) "Running" else "Paused"}"
                    },
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onRefresh) {
                Icon(Symbols.Refresh, "Refresh server queue", Modifier.size(19.dp), tint = Ink.Muted)
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = if (status.isRunning) onStop else onStart,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (status.isRunning) Ink.Raised else Ink.Accent,
                    contentColor = if (status.isRunning) Ink.Text else Ink.OnAccent,
                ),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
            ) {
                Icon(if (status.isRunning) Symbols.Pause else Symbols.Play, null, Modifier.size(16.dp))
                Spacer(Modifier.width(7.dp))
                Text(if (status.isRunning) "Pause" else "Start", style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = status.queue.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(.5.dp, Ink.Line),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
            ) {
                Text("Clear queue", color = if (status.queue.isNotEmpty()) Ink.Error else Ink.Muted)
            }
        }

        if (status.queue.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), contentAlignment = Alignment.Center) {
                Text("No chapters queued on Suwayomi-Server.", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f, fill = false).fillMaxWidth(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(status.queue, key = { idx, item -> "srvq:${item.chapterRemoteId}:$idx" }) { _, item ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Ink.Raised.copy(alpha = .55f))
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val safeProgress = if (item.progress.isFinite()) item.progress.coerceIn(0f, 1f) else 0f
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.mangaTitle.ifBlank { "Manga #${item.mangaRemoteId}" }, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val pct = (safeProgress * 100f).roundToInt().coerceIn(0, 100)
                                val stateLabel = item.state.lowercase().replaceFirstChar { it.uppercase() }
                                Text(
                                    "${item.chapterName.ifBlank { "Chapter #${item.chapterRemoteId}" }} · $stateLabel${if (pct in 1..99) " ($pct%)" else ""}",
                                    color = if (item.state.equals("ERROR", ignoreCase = true)) Ink.Error else Ink.Muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton({ onDequeue(item.chapterRemoteId) }) {
                                Icon(Symbols.Close, "Remove from queue", Modifier.size(18.dp), tint = Ink.Muted)
                            }
                        }
                        if (item.state.equals("DOWNLOADING", ignoreCase = true)) {
                            LinearProgressIndicator(
                                progress = { safeProgress },
                                modifier = Modifier.fillMaxWidth().padding(end = 8.dp).height(2.5.dp).clip(RoundedCornerShape(2.dp)),
                                color = Ink.Accent,
                                trackColor = Ink.Line,
                                drawStopIndicator = {},
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear server download queue?") },
            text = { Text("Cancels all ${status.queue.size} pending downloads on Suwayomi-Server.") },
            confirmButton = {
                TextButton({
                    confirmClear = false
                    onClear()
                }) { Text("Clear", color = Ink.Error) }
            },
            dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
private fun CompactNumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(label, color = Ink.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(bottom = 5.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.Raised)
                .border(.5.dp, Ink.Line.copy(alpha = .7f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = { raw ->
                    if (raw.all { it.isDigit() || it == '.' }) onValueChange(raw)
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
                cursorBrush = SolidColor(Ink.Accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun formatRawNumber(value: Float): String {
    val asInt = value.toInt()
    return if (value == asInt.toFloat()) asInt.toString() else value.toString()
}

@Composable
fun RemoveMangaDownloadsSheet(
    localCount: Int,
    localBytes: Long,
    serverCount: Int,
    hasServer: Boolean,
    onClearLocal: () -> Unit,
    onClearServer: () -> Unit,
    dismiss: () -> Unit,
) {
    var pendingTarget by remember { mutableStateOf<String?>(null) }

    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text("Remove all downloads", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Choose whether to clear offline copies on this device or cached chapters on your Suwayomi server. Your reading progress will be kept.",
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            ActionRow(
                label = "Clear device downloads",
                icon = Symbols.Download,
                subtitle = if (localCount > 0) "$localCount chapter${if (localCount == 1) "" else "s"} · ${formatBytes(localBytes)} on this device"
                else "No chapters saved on this device",
            ) {
                if (localCount > 0) pendingTarget = "local"
            }
            if (hasServer) {
                ActionRow(
                    label = "Clear server downloads",
                    icon = Symbols.Server,
                    subtitle = if (serverCount > 0) "$serverCount cached chapter${if (serverCount == 1) "" else "s"} detected · clears all on Suwayomi"
                    else "Removes all downloaded chapters on Suwayomi-Server",
                ) {
                    pendingTarget = "server"
                }
            }
        }
    }

    if (pendingTarget != null) {
        val isServer = pendingTarget == "server"
        AlertDialog(
            onDismissRequest = { pendingTarget = null },
            title = { Text(if (isServer) "Clear all server downloads?" else "Clear all device downloads?") },
            text = {
                Text(
                    if (isServer) "Deletes every downloaded chapter stored on your Suwayomi server. Your library and reading progress will be kept."
                    else "Frees ${formatBytes(localBytes)} on this device. Your reading progress will be kept.",
                )
            },
            confirmButton = {
                TextButton({
                    pendingTarget = null
                    if (isServer) onClearServer() else onClearLocal()
                    dismiss()
                }) { Text("Remove", color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingTarget = null }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
fun MangaMigrateScreen(
    state: MangaMigrationState,
    vm: MangaViewModel,
    onBack: () -> Unit,
) {
    val queryState = key(state.sourceSeries.id) { rememberTextFieldState(initialText = state.query) }
    val focusManager = LocalFocusManager.current

    PredictiveBackContainer(onBack = onBack) {
    Surface(Modifier.fillMaxSize(), color = Ink.Background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onBack) { Icon(Symbols.Back, "Back", tint = Ink.Text) }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text("Migrate entry", style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                    val sub = buildList {
                        add(state.sourceSeries.title)
                        if (state.sourceSeries.sourceName.isNotBlank()) add(state.sourceSeries.sourceName)
                    }.joinToString(" · ")
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Box(Modifier.padding(horizontal = 20.dp)) {
                SearchField(
                    state = queryState,
                    placeholder = "Search alternative providers…",
                    onSearch = {
                        focusManager.clearFocus()
                        val q = queryState.text.toString()
                        if (q.isNotBlank()) vm.runMigrationSearch(q)
                    },
                    trailing = {
                        if (queryState.text.isNotEmpty()) {
                            IconButton({
                                focusManager.clearFocus()
                                vm.runMigrationSearch(queryState.text.toString())
                            }) {
                                Icon(Symbols.Forward, "Search providers", Modifier.size(18.dp), tint = Ink.Accent)
                            }
                        } else {
                            Spacer(Modifier.width(12.dp))
                        }
                    },
                )
            }

            Spacer(Modifier.height(12.dp))

            if (state.searching && state.results.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = Ink.Accent, strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("Searching providers…", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else if (state.results.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No providers available", style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Install an extension in Browse → Extensions to migrate this series.",
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.results, key = { "mig:${it.source.id}" }) { result ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Ink.Surface.copy(alpha = .75f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(result.source.displayName, color = Ink.Text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                Text(result.source.lang.uppercase(), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                            }
                            when {
                                result.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Ink.Accent, trackColor = Ink.Line)
                                result.error != null -> Text(result.error, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                result.items.isEmpty() -> Text("No matching titles", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(result.items.distinctBy { it.remoteId }.take(15), key = { "${result.source.id}:${it.remoteId}" }) { candidate ->
                                        Column(
                                            Modifier
                                                .width(96.dp)
                                                .clickable { vm.selectMigrationTarget(candidate) },
                                        ) {
                                            Box {
                                                BrowseRemoteCover(candidate, vm, Modifier.width(96.dp).height(140.dp))
                                                if (candidate.inLibrary) {
                                                    Surface(
                                                        color = Ink.Background.copy(alpha = .9f),
                                                        shape = RoundedCornerShape(6.dp),
                                                        modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
                                                    ) {
                                                        Text("In library", color = Ink.Accent, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.height(5.dp))
                                            Text(candidate.title, color = Ink.Text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

    val target = state.selectedTarget
    if (target != null) {
        MangaMigrateConfirmSheet(
            state = state,
            target = target,
            vm = vm,
            onConfirm = vm::executeMigration,
            dismiss = vm::dismissMigrationConfirm,
        )
    }
}

@Composable
private fun MangaMigrateConfirmSheet(
    state: MangaMigrationState,
    target: RemoteMangaSeries,
    vm: MangaViewModel,
    onConfirm: (MigrationOptions) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    var copyProgress by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var copyCategories by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var removeOld by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var deleteOldLocal by rememberSaveable(target.remoteId) { mutableStateOf(false) }

    ReaderSheet(dismiss) {
        Text("Confirm migration", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(14.dp))
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 26.dp),
        ) {
            // Side-by-side comparison card (From -> To)
            Surface(
                color = Ink.Raised.copy(alpha = .55f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .6f)),
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MangaCover(state.sourceSeries.id, state.sourceSeries.title, state.sourceSeries.coverPath, context, Modifier.width(44.dp).height(64.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text("FROM", color = Ink.Muted, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
                            Text(state.sourceSeries.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                buildList {
                                    add(state.sourceSeries.sourceName.ifBlank { "Current provider" })
                                    if (state.sourceChapterCount > 0) add("${state.sourceChapterCount} ch")
                                    if (state.sourceReadCount > 0) add("${state.sourceReadCount} read")
                                }.joinToString(" · "),
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    HorizontalDivider(color = Ink.Line.copy(alpha = .6f))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrowseRemoteCover(target, vm, Modifier.width(44.dp).height(64.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text("TO", color = Ink.Accent, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
                            Text(target.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val targetMeta = when {
                                state.previewLoading -> "Checking chapters on new provider…"
                                state.previewError != null -> state.previewError
                                state.preview != null -> {
                                    val chs = state.preview.targetChapters
                                    val latest = chs.maxOfOrNull { it.chapterNumber }?.takeIf { it >= 0f }
                                    buildList {
                                        add(state.preview.targetSeries.sourceName.ifBlank { target.sourceName.ifBlank { "New provider" } })
                                        add("${chs.size} chapters")
                                        if (latest != null) add("latest ${formatChapterNumber(latest)}")
                                        if (state.sourceReadCount > 0) add("${state.matchedReadCount}/${state.sourceReadCount} read matched")
                                    }.joinToString(" · ")
                                }
                                else -> target.sourceName.ifBlank { "New provider" }
                            }
                            Text(
                                targetMeta,
                                color = if (state.previewError != null) Ink.Error else Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.previewLoading) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Accent, strokeWidth = 2.dp)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Transfer data", color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))

            MigrationOptionRow(
                label = "Copy reading progress",
                subtitle = "Transfer read chapters and bookmarks by chapter number",
                checked = copyProgress,
                onCheckedChange = { copyProgress = it },
            )
            MigrationOptionRow(
                label = "Copy shelves",
                subtitle = "Keep the same Suwayomi categories",
                checked = copyCategories,
                onCheckedChange = { copyCategories = it },
            )
            MigrationOptionRow(
                label = "Remove old entry from library",
                subtitle = "Uncheck to keep both entries (copy instead of migrate)",
                checked = removeOld,
                onCheckedChange = { removeOld = it },
            )
            if (state.sourceSeries.downloadedCount > 0) {
                MigrationOptionRow(
                    label = "Delete old device downloads",
                    subtitle = "Removes ${state.sourceSeries.downloadedCount} locally saved chapters",
                    checked = deleteOldLocal,
                    onCheckedChange = { deleteOldLocal = it },
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = dismiss,
                    enabled = !state.migrating,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = Ink.Text)
                }
                Button(
                    onClick = {
                        onConfirm(
                            MigrationOptions(
                                copyProgress = copyProgress,
                                copyCategories = copyCategories,
                                removeOldFromLibrary = removeOld,
                                deleteOldLocalDownloads = deleteOldLocal,
                            ),
                        )
                    },
                    enabled = !state.migrating && !state.previewLoading && state.previewError == null,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                    modifier = Modifier.weight(1.3f).heightIn(min = 48.dp),
                ) {
                    if (state.migrating) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Ink.OnAccent, strokeWidth = 2.dp)
                    } else {
                        Icon(Symbols.Migrate, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(if (removeOld) "Migrate" else "Copy", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun MigrationOptionRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
