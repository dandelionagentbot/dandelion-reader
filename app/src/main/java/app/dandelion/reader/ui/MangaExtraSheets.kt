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
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.SuwayomiServerDownloadStatus
import kotlin.math.roundToInt

enum class MangaDownloadDestination(val label: String, val subtitle: String) {
    LOCAL("This device", "Offline on this device"),
    SERVER("Suwayomi server", "Cached for all devices"),
}

@Composable
@ReadOnlyComposable
private fun MangaDownloadDestination.localizedLabel(): String = when (this) {
    MangaDownloadDestination.LOCAL -> t("This device", "Este dispositivo")
    MangaDownloadDestination.SERVER -> t("Suwayomi server", "Servidor Suwayomi")
}

@Composable
@ReadOnlyComposable
private fun MangaDownloadDestination.localizedSubtitle(): String = when (this) {
    MangaDownloadDestination.LOCAL -> t("Offline on this device", "Sin conexión en este dispositivo")
    MangaDownloadDestination.SERVER -> t("Cached for all devices", "En caché para todos los dispositivos")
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
@ReadOnlyComposable
private fun ChapterSelectionPreset.localizedLabel(): String = when (this) {
    ChapterSelectionPreset.NEXT_5_UNREAD -> t("Next 5 unread", "Siguientes 5 sin leer")
    ChapterSelectionPreset.NEXT_10_UNREAD -> t("Next 10 unread", "Siguientes 10 sin leer")
    ChapterSelectionPreset.ALL_UNREAD -> t("All unread", "Todos sin leer")
    ChapterSelectionPreset.ALL_READ -> t("All read", "Todos los leídos")
    ChapterSelectionPreset.ALL -> t("All chapters", "Todos los capítulos")
    ChapterSelectionPreset.RANGE -> t("Custom range", "Rango personalizado")
    ChapterSelectionPreset.MANUAL -> t("Select chapters", "Elegir capítulos")
}

@Composable
fun MangaDownloadSheet(
    series: MangaSeriesEntity,
    chapters: List<MangaChapterEntity>,
    localMode: Boolean = false,
    onDownloadLocal: (List<String>) -> Unit,
    onDownloadServer: (List<String>) -> Unit,
    onDeleteLocal: () -> Unit,
    onDeleteServer: (List<String>) -> Unit,
    dismiss: () -> Unit,
) {
    var destination by rememberSaveable { mutableStateOf(MangaDownloadDestination.LOCAL) }
    val effectiveDestination = if (localMode) MangaDownloadDestination.LOCAL else destination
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
        if (effectiveDestination == MangaDownloadDestination.LOCAL) ch.isDownloaded || ch.isDownloadActive
        else ch.serverDownloaded
    }

    val matchingChapters = remember(chaptersAsc, preset, effectiveDestination, rangeStartText, rangeEndText, manualSelected) {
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
    val serverDownloadedIds = remember(chapters, localMode) {
        if (localMode) emptyList() else chapters.filter { it.serverDownloaded }.map { it.id }
    }

    val lang = LocalAppLanguage.current
    ReaderSheet(dismiss) {
        Text(
            t("Download chapters", "Descargar capítulos"),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(4.dp))
        val countsLine = buildList {
            add(tr("${chapters.count { !it.isRead }} unread", "${chapters.count { !it.isRead }} sin leer", lang))
            if (localDownloadedCount > 0) add(tr("$localDownloadedCount on device", "$localDownloadedCount en el dispositivo", lang))
            if (!localMode && serverDownloadedIds.isNotEmpty()) add(tr("${serverDownloadedIds.size} on server", "${serverDownloadedIds.size} en el servidor", lang))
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
                    if (!localMode) {
                        Text(t("Save to", "Guardar en"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 10.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Ink.Raised, RoundedCornerShape(12.dp))
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MangaDownloadDestination.entries.forEach { dest ->
                                val active = dest == effectiveDestination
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
                                            dest.localizedLabel(),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (active) Ink.Accent else Ink.Text,
                                            maxLines = 1,
                                        )
                                        Text(
                                            dest.localizedSubtitle(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Ink.Muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(t("Chapters", "Capítulos"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = if (localMode) 2.dp else 20.dp, bottom = 6.dp))
                    val unreadRemaining = remember(chaptersAsc, effectiveDestination) { chaptersAsc.count { !it.isRead && !isAlreadyDownloaded(it) } }
                    val readRemaining = remember(chaptersAsc, effectiveDestination) { chaptersAsc.count { it.isRead && !isAlreadyDownloaded(it) } }
                    val allRemaining = remember(chaptersAsc, effectiveDestination) { chaptersAsc.count { !isAlreadyDownloaded(it) } }
                    Column(Modifier.fillMaxWidth()) {
                        ChapterSelectionPreset.entries.forEachIndexed { idx, option ->
                            val selectedOption = preset == option
                            val optionCount: Int? = when (option) {
                                ChapterSelectionPreset.NEXT_5_UNREAD -> minOf(5, unreadRemaining)
                                ChapterSelectionPreset.NEXT_10_UNREAD -> minOf(10, unreadRemaining)
                                ChapterSelectionPreset.ALL_UNREAD -> unreadRemaining
                                ChapterSelectionPreset.ALL_READ -> readRemaining
                                ChapterSelectionPreset.ALL -> allRemaining
                                else -> null
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { preset = option }
                                    .semantics { selected = selectedOption }
                                    .padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    option.localizedLabel(),
                                    color = if (selectedOption) Ink.Accent else Ink.Text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selectedOption) FontWeight.Medium else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (optionCount != null) {
                                    Text(
                                        optionCount.toString(),
                                        color = if (selectedOption) Ink.Accent else Ink.Muted,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(end = if (selectedOption) 8.dp else 0.dp),
                                    )
                                }
                                if (selectedOption) {
                                    Icon(Symbols.Check, null, Modifier.size(16.dp), tint = Ink.Accent)
                                }
                            }
                            if (idx < ChapterSelectionPreset.entries.lastIndex) {
                                HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                            }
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
                                label = t("From chapter", "Desde el capítulo"),
                                value = rangeStartText,
                                onValueChange = { rangeStartText = it },
                                modifier = Modifier.weight(1f),
                            )
                            CompactNumberField(
                                label = t("To chapter", "Hasta el capítulo"),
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
                                if (manualSelected.size == newCount) t("$newCount chosen", "$newCount elegidos") else t("$newCount new · ${manualSelected.size} chosen", "$newCount nuevos · ${manualSelected.size} elegidos"),
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { manualSelected = chaptersAsc.filter { !it.isRead }.map { it.id }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(t("Unread", "Sin leer"), style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { manualSelected = chaptersAsc.map { it.id }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(t("All", "Todos"), style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { manualSelected = emptySet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text(t("None", "Ninguno"), style = MaterialTheme.typography.labelMedium) }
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
                                if (effectiveDestination == MangaDownloadDestination.LOCAL) t("Saved", "Guardado") else t("On server", "En servidor"),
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
                    val destLabel = if (effectiveDestination == MangaDownloadDestination.LOCAL) t("to device", "al dispositivo") else t("on server", "en el servidor")
                    Button(
                        onClick = {
                            if (effectiveDestination == MangaDownloadDestination.LOCAL) onDownloadLocal(targetIds)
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
                            if (effectiveDestination == MangaDownloadDestination.LOCAL) Symbols.Download else Symbols.Server,
                            null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (targetIds.isEmpty()) t("No chapters to download", "No hay capítulos por descargar")
                            else if (targetIds.size == 1) t("Download 1 chapter $destLabel", "Descargar 1 capítulo $destLabel")
                            else t("Download ${targetIds.size} chapters $destLabel", "Descargar ${targetIds.size} capítulos $destLabel"),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (localDownloadedCount > 0 || serverDownloadedIds.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(top = 18.dp, bottom = 6.dp), color = Ink.Line)
                        if (localDownloadedCount > 0) {
                            ActionRow(
                                label = t("Delete device downloads", "Eliminar descargas del dispositivo"),
                                icon = Symbols.Delete,
                                subtitle = if (localDownloadedCount == 1) t("1 chapter saved locally", "1 capítulo guardado en el dispositivo")
                                else t("$localDownloadedCount chapters saved locally", "$localDownloadedCount capítulos guardados en el dispositivo"),
                            ) {
                                pendingDelete = "local"
                            }
                        }
                        if (serverDownloadedIds.isNotEmpty()) {
                            ActionRow(
                                label = t("Delete server downloads", "Eliminar descargas del servidor"),
                                icon = Symbols.Delete,
                                subtitle = if (serverDownloadedIds.size == 1) t("1 chapter cached on Suwayomi", "1 capítulo en caché en Suwayomi")
                                else t("${serverDownloadedIds.size} chapters cached on Suwayomi", "${serverDownloadedIds.size} capítulos en caché en Suwayomi"),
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
            title = { Text(if (isServer) t("Delete server downloads?", "¿Eliminar las descargas del servidor?") else t("Delete device downloads?", "¿Eliminar las descargas del dispositivo?")) },
            text = {
                Text(
                    if (isServer) t(
                        "Deletes ${serverDownloadedIds.size} downloaded chapter${if (serverDownloadedIds.size == 1) "" else "s"} for \"${series.title}\" on Suwayomi.",
                        "Elimina ${serverDownloadedIds.size} ${if (serverDownloadedIds.size == 1) "capítulo descargado" else "capítulos descargados"} de \"${series.title}\" en Suwayomi.",
                    )
                    else t(
                        "Removes $localDownloadedCount offline chapter${if (localDownloadedCount == 1) "" else "s"} for \"${series.title}\" from this device.",
                        "Elimina $localDownloadedCount ${if (localDownloadedCount == 1) "capítulo sin conexión" else "capítulos sin conexión"} de \"${series.title}\" de este dispositivo.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    pendingDelete = null
                    if (isServer) onDeleteServer(serverDownloadedIds) else onDeleteLocal()
                    dismiss()
                }) { Text(t("Delete", "Eliminar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text(t("Cancel", "Cancelar")) } },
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
    val lang = LocalAppLanguage.current

    ReaderSheet(dismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(t("Server download queue", "Cola de descargas del servidor"), style = MaterialTheme.typography.headlineMedium)
                Text(
                    when {
                        status.queue.isEmpty() -> if (status.isRunning) t("Idle · downloader running", "Inactivo · descargador activo") else t("Queue is empty", "La cola está vacía")
                        else -> t(
                            "${status.queue.size} item${if (status.queue.size == 1) "" else "s"} · ${if (status.isRunning) "Running" else "Paused"}",
                            "${status.queue.size} ${if (status.queue.size == 1) "elemento" else "elementos"} · ${if (status.isRunning) "En ejecución" else "En pausa"}",
                        )
                    },
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onRefresh) {
                Icon(Symbols.Refresh, t("Refresh server queue", "Actualizar cola del servidor"), Modifier.size(19.dp), tint = Ink.Muted)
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
                Text(if (status.isRunning) t("Pause", "Pausar") else t("Start", "Iniciar"), style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = status.queue.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(.5.dp, Ink.Line),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
            ) {
                Text(t("Clear queue", "Vaciar cola"), color = if (status.queue.isNotEmpty()) Ink.Error else Ink.Muted)
            }
        }

        if (status.queue.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), contentAlignment = Alignment.Center) {
                Text(t("No chapters queued on Suwayomi-Server.", "No hay capítulos en cola en Suwayomi-Server."), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f, fill = false).fillMaxWidth(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 24.dp),
            ) {
                itemsIndexed(status.queue, key = { idx, item -> "srvq:${item.chapterRemoteId}:$idx" }) { idx, item ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val safeProgress = if (item.progress.isFinite()) item.progress.coerceIn(0f, 1f) else 0f
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.mangaTitle.ifBlank { "Manga #${item.mangaRemoteId}" }, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val pct = (safeProgress * 100f).roundToInt().coerceIn(0, 100)
                                val stateLabel = SharedLabels.serverDownloadItemState(item.state, lang)
                                Text(
                                    "${item.chapterName.ifBlank { tr("Chapter #${item.chapterRemoteId}", "Capítulo #${item.chapterRemoteId}", lang) }} · $stateLabel${if (pct in 1..99) " ($pct%)" else ""}",
                                    color = if (item.state.equals("ERROR", ignoreCase = true)) Ink.Error else Ink.Muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton({ onDequeue(item.chapterRemoteId) }) {
                                Icon(Symbols.Close, t("Remove from queue", "Quitar de la cola"), Modifier.size(18.dp), tint = Ink.Muted)
                            }
                        }
                        if (item.state.equals("DOWNLOADING", ignoreCase = true)) {
                            LinearProgressIndicator(
                                progress = { safeProgress },
                                modifier = Modifier.fillMaxWidth().padding(end = 8.dp).height(2.dp).clip(RoundedCornerShape(1.dp)),
                                color = Ink.Accent,
                                trackColor = Ink.Line.copy(alpha = .5f),
                                drawStopIndicator = {},
                            )
                        }
                    }
                    if (idx < status.queue.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(t("Clear server download queue?", "¿Vaciar la cola de descargas del servidor?")) },
            text = { Text(t("Cancels all ${status.queue.size} pending downloads on Suwayomi-Server.", "Cancela las ${status.queue.size} descargas pendientes en Suwayomi-Server.")) },
            confirmButton = {
                TextButton({
                    confirmClear = false
                    onClear()
                }) { Text(t("Clear", "Vaciar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ confirmClear = false }) { Text(t("Cancel", "Cancelar")) } },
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
            Text(t("Remove all downloads", "Eliminar todas las descargas"), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                if (hasServer) {
                    t(
                        "Choose whether to clear offline copies on this device or cached chapters on your Suwayomi server. Your reading progress will be kept.",
                        "Elige si quieres borrar las copias sin conexión de este dispositivo o los capítulos en caché de tu servidor Suwayomi. Se conservará tu progreso de lectura.",
                    )
                } else {
                    t(
                        "Removes offline chapter copies stored on this device. Your reading progress will be kept.",
                        "Elimina las copias sin conexión de los capítulos guardados en este dispositivo. Se conservará tu progreso de lectura.",
                    )
                },
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            ActionRow(
                label = t("Clear device downloads", "Borrar descargas del dispositivo"),
                icon = Symbols.Download,
                subtitle = if (localCount > 0) {
                    if (localCount == 1) t("1 chapter · ${formatBytes(localBytes)} on this device", "1 capítulo · ${formatBytes(localBytes)} en este dispositivo")
                    else t("$localCount chapters · ${formatBytes(localBytes)} on this device", "$localCount capítulos · ${formatBytes(localBytes)} en este dispositivo")
                } else t("No chapters saved on this device", "No hay capítulos guardados en este dispositivo"),
            ) {
                if (localCount > 0) pendingTarget = "local"
            }
            if (hasServer) {
                ActionRow(
                    label = t("Clear server downloads", "Borrar descargas del servidor"),
                    icon = Symbols.Server,
                    subtitle = if (serverCount > 0) {
                        if (serverCount == 1) t("1 cached chapter detected · clears all on Suwayomi", "1 capítulo en caché detectado · borra todo en Suwayomi")
                        else t("$serverCount cached chapters detected · clears all on Suwayomi", "$serverCount capítulos en caché detectados · borra todo en Suwayomi")
                    } else t("Removes all downloaded chapters on Suwayomi-Server", "Elimina todos los capítulos descargados en Suwayomi-Server"),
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
            title = { Text(if (isServer) t("Clear all server downloads?", "¿Borrar todas las descargas del servidor?") else t("Clear all device downloads?", "¿Borrar todas las descargas del dispositivo?")) },
            text = {
                Text(
                    if (isServer) t(
                        "Deletes every downloaded chapter stored on your Suwayomi server. Your library and reading progress will be kept.",
                        "Elimina todos los capítulos descargados almacenados en tu servidor Suwayomi. Tu biblioteca y tu progreso de lectura se conservarán.",
                    )
                    else t(
                        "Frees ${formatBytes(localBytes)} on this device. Your reading progress will be kept.",
                        "Libera ${formatBytes(localBytes)} en este dispositivo. Se conservará tu progreso de lectura.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    pendingTarget = null
                    if (isServer) onClearServer() else onClearLocal()
                    dismiss()
                }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ pendingTarget = null }) { Text(t("Cancel", "Cancelar")) } },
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
                IconButton(onBack) { Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text) }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(t("Migrate entry", "Migrar serie"), style = MaterialTheme.typography.titleLarge, color = Ink.Text)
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
                    placeholder = t("Search alternative providers…", "Buscar fuentes alternativas…"),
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
                                Icon(Symbols.Forward, t("Search providers", "Buscar fuentes"), Modifier.size(18.dp), tint = Ink.Accent)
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
                        Text(t("Searching providers…", "Buscando en fuentes…"), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else if (state.results.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("No providers available", "No hay fuentes disponibles"), style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            t(
                                "Install an extension in Browse → Extensions to migrate this series.",
                                "Instala una extensión en Explorar → Extensiones para migrar esta serie.",
                            ),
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
                                result.items.isEmpty() -> Text(t("No matching titles", "No hay títulos coincidentes"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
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
                                                    CoverCornerTag(
                                                        shape = RoundedCornerShape(topStart = 6.dp, bottomEnd = 6.dp),
                                                        modifier = Modifier.align(Alignment.TopStart),
                                                    ) {
                                                        Text(t("In library", "En biblioteca"), color = Ink.Accent, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
    val lang = LocalAppLanguage.current
    var copyProgress by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var copyCategories by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var removeOld by rememberSaveable(target.remoteId) { mutableStateOf(true) }
    var deleteOldLocal by rememberSaveable(target.remoteId) { mutableStateOf(false) }

    ReaderSheet(dismiss) {
        Text(t("Confirm migration", "Confirmar migración"), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp))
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
                            Text(t("FROM", "DESDE"), color = Ink.Muted, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
                            Text(state.sourceSeries.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                buildList {
                                    add(state.sourceSeries.sourceName.ifBlank { tr("Current provider", "Fuente actual", lang) })
                                    if (state.sourceChapterCount > 0) add(tr("${state.sourceChapterCount} ch", "${state.sourceChapterCount} cap.", lang))
                                    if (state.sourceReadCount > 0) add(tr("${state.sourceReadCount} read", "${state.sourceReadCount} leídos", lang))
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
                            Text(t("TO", "HASTA"), color = Ink.Accent, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
                            Text(target.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val targetMeta = when {
                                state.previewLoading -> t("Checking chapters on new provider…", "Comprobando capítulos en la nueva fuente…")
                                state.previewError != null -> state.previewError
                                state.preview != null -> {
                                    val chs = state.preview.targetChapters
                                    val latest = chs.maxOfOrNull { it.chapterNumber }?.takeIf { it >= 0f }
                                    buildList {
                                        add(state.preview.targetSeries.sourceName.ifBlank { target.sourceName.ifBlank { tr("New provider", "Nueva fuente", lang) } })
                                        add(tr("${chs.size} chapters", "${chs.size} capítulos", lang))
                                        if (latest != null) add(tr("latest ${formatChapterNumber(latest, lang)}", "último ${formatChapterNumber(latest, lang)}", lang))
                                        if (state.sourceReadCount > 0) add(tr("${state.matchedReadCount}/${state.sourceReadCount} read matched", "${state.matchedReadCount}/${state.sourceReadCount} leídos emparejados", lang))
                                    }.joinToString(" · ")
                                }
                                else -> target.sourceName.ifBlank { tr("New provider", "Nueva fuente", lang) }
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
            Text(t("Transfer data", "Transferir datos"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))

            MigrationOptionRow(
                label = t("Copy reading progress", "Copiar progreso de lectura"),
                subtitle = t("Transfer read chapters and bookmarks by chapter number", "Transfiere capítulos leídos y marcadores según el número de capítulo"),
                checked = copyProgress,
                onCheckedChange = { copyProgress = it },
            )
            MigrationOptionRow(
                label = t("Copy shelves", "Copiar estanterías"),
                subtitle = t("Keep the same Suwayomi categories", "Mantiene las mismas categorías de Suwayomi"),
                checked = copyCategories,
                onCheckedChange = { copyCategories = it },
            )
            MigrationOptionRow(
                label = t("Remove old entry from library", "Quitar la entrada anterior de la biblioteca"),
                subtitle = t("Uncheck to keep both entries (copy instead of migrate)", "Desmarca para conservar ambas entradas (copiar en lugar de migrar)"),
                checked = removeOld,
                onCheckedChange = { removeOld = it },
            )
            if (state.sourceSeries.downloadedCount > 0) {
                MigrationOptionRow(
                    label = t("Delete old device downloads", "Eliminar descargas anteriores del dispositivo"),
                    subtitle = t("Removes ${state.sourceSeries.downloadedCount} locally saved chapters", "Elimina ${state.sourceSeries.downloadedCount} capítulos guardados localmente"),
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
                    Text(t("Cancel", "Cancelar"), color = Ink.Text)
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
                        Text(if (removeOld) t("Migrate", "Migrar") else t("Copy", "Copiar"), style = MaterialTheme.typography.labelLarge)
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
