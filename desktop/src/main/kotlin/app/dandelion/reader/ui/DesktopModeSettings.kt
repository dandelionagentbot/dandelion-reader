package app.dandelion.reader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.network.SuwayomiServerDownloadStatus
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private typealias ChangeSettings = ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit

@Composable
internal fun BookReadingSettings(p: DesktopAppPreferences, change: ChangeSettings) {
    DesktopSettingsSwitchRow(t("Tap zones", "Zonas táctiles"), t("Click the page edges to turn pages", "Pulsa los bordes para pasar página"), p.pdfTapZones) { v -> change { it.copy(pdfTapZones = v) } }
    DesktopSettingsSwitchRow(t("Crop white margins", "Recortar márgenes blancos"), t("Trim empty page borders while reading", "Recorta los bordes vacíos de la página al leer"), p.cropMargins) { v -> change { it.copy(cropMargins = v) } }
    DesktopSettingsSwitchRow(t("Double-page on wide windows", "Doble página en ventanas anchas"), t("Pair pages in paged modes", "Empareja páginas en los modos paginados"), p.pdfDoublePageAutoWide) { v -> change { it.copy(pdfDoublePageAutoWide = v) } }
    if (p.mode == ReadingMode.DOUBLE_PAGE || p.pdfDoublePageAutoWide) {
        DesktopSettingsSwitchRow(t("Right-to-left spreads", "Doble página de derecha a izquierda"), t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"), p.pdfDoublePageRtl) { v -> change { it.copy(pdfDoublePageRtl = v) } }
    }
}

@Composable
internal fun MangaSettings(
    p: DesktopAppPreferences, change: ChangeSettings, server: SuwayomiConnection?,
    categories: List<MangaCategoryEntity>, library: List<MangaSeriesWithCategories>, selectedShelf: Int?,
    repo: DesktopMangaRepository?, openServers: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    DesktopSectionLabel(t("Reading", "Lectura"), topPadding = 22.dp)
    DesktopSettingsSwitchRow(t("Incognito mode", "Modo incógnito"), t("Pause reading history and Suwayomi progress sync", "Pausa el historial y la sincronización del progreso con Suwayomi"), p.mangaIncognito) { v -> change { it.copy(mangaIncognito = v) } }
    DesktopSettingsSwitchRow(t("New chapter notifications", "Notificaciones de nuevos capítulos"), t("Check Suwayomi periodically for new chapters", "Comprueba Suwayomi periódicamente en busca de capítulos nuevos"), p.mangaNotifyNewChapters) { v -> change { it.copy(mangaNotifyNewChapters = v) } }
    DesktopSectionLabel(t("Fallback reader mode", "Modo de lectura alternativo"), topPadding = 12.dp)
    Text(t("Manhwa and Manhua use Webtoon. Manga reads right to left. Series overrides take priority.",
        "Manhwa y Manhua usan Webtoon. Manga se lee de derecha a izquierda. Los ajustes de cada serie tienen prioridad."), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(8.dp))
    CleanSegmentedTray(MangaReaderMode.entries, p.mangaReaderMode, { SharedLabels.mangaReaderMode(it.name, lang) },
        { mode -> change { it.copy(mangaReaderMode = mode) } }, Modifier.fillMaxWidth())

    DesktopSectionLabel("Suwayomi")
    DesktopActionRow(t("Manage servers", "Gestionar servidores"), Symbols.Server, server?.displayName, onClick = openServers)
    if (server != null && repo != null) {
        ShelfSettings(p, change, categories, library, repo)
        MangaServerActions(repo, server.id, categories.firstOrNull { it.id == selectedShelf })
    }
    DesktopSectionLabel(t("Reader background", "Fondo del lector"))
    CleanSegmentedTray(MangaBackground.entries, p.mangaReaderBackground, { SharedLabels.mangaBackground(it.name, lang) },
        { bg -> change { it.copy(mangaReaderBackground = bg) } }, Modifier.fillMaxWidth())
    DesktopSettingsSwitchRow(t("Right-to-left spreads", "Doble página de derecha a izquierda"), t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"), p.mangaDoublePageRtl) { v -> change { it.copy(mangaDoublePageRtl = v) } }
    Text(t("Preload pages: ${p.mangaPreloadPages}", "Páginas para precargar: ${p.mangaPreloadPages}"), color = Ink.Text)
    Slider(p.mangaPreloadPages.toFloat(), { v -> change { it.copy(mangaPreloadPages = v.roundToInt()) } }, valueRange = 1f..10f, steps = 8)
    Text(t("Webtoon side padding: ${p.mangaWebtoonSidePadding} dp", "Margen lateral de webtoon: ${p.mangaWebtoonSidePadding} dp"), color = Ink.Text)
    Slider(p.mangaWebtoonSidePadding.toFloat(), { v -> change { it.copy(mangaWebtoonSidePadding = v.roundToInt()) } }, valueRange = 0f..360f)
}

@Composable
private fun ShelfSettings(p: DesktopAppPreferences, change: ChangeSettings, categories: List<MangaCategoryEntity>, library: List<MangaSeriesWithCategories>, repo: DesktopMangaRepository) {
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val counts = remember(library) { library.flatMap { it.categoryIds }.groupingBy { it }.eachCount() }
    DesktopSectionLabel(t("Manage shelves", "Gestionar estanterías"), topPadding = 12.dp)
    DesktopSettingsSwitchRow(t("Show “All” shelf", "Mostrar estantería «Todos»"), t("Combine all categories, including hidden shelves", "Combina todas las categorías, incluidas las ocultas"), p.mangaShowAllShelf) { v -> change { it.copy(mangaShowAllShelf = v) } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(name, { name = it.take(80); error = null }, Modifier.weight(1f), singleLine = true,
            enabled = !creating, label = { Text(t("New shelf on Suwayomi", "Nueva estantería en Suwayomi")) }, isError = error != null)
        Button(enabled = name.isNotBlank() && !creating, shape = RoundedCornerShape(8.dp), onClick = {
            creating = true
            scope.launch {
                repo.createCategory(name.trim()).onSuccess { name = "" }.onFailure { error = it.message }
                creating = false
            }
        }) { Text(t("Create", "Crear")) }
    }
    error?.let { Text(it, color = Ink.Error) }
    DesktopSectionLabel(t("Visible shelves on this computer", "Estanterías visibles en este ordenador"), topPadding = 14.dp)
    LazyColumn(Modifier.heightIn(max = 260.dp)) {
        items(categories, key = { it.id }) { cat ->
            Row(Modifier.fillMaxWidth().clickable { repo.db.setMangaCategoryHidden(cat.serverId, cat.id, !cat.hidden) }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(!cat.hidden, onCheckedChange = null)
                Text(cat.name, Modifier.weight(1f).padding(start = 12.dp), color = Ink.Text)
                Text("${counts[cat.id] ?: 0}", color = Ink.Muted)
            }
        }
    }
}

@Composable
private fun MangaServerActions(repo: DesktopMangaRepository, serverId: String, shelf: MangaCategoryEntity?) {
    val scope = rememberCoroutineScope()
    var queue by remember { mutableStateOf<SuwayomiServerDownloadStatus?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            runCatching { action() }.onFailure { message = it.message }
            busy = false
        }
    }
    DesktopActionRow(t("Server download queue", "Cola de descargas del servidor"), Symbols.Download) {
        runAction { queue = repo.fetchServerDownloadStatus().getOrThrow() }
    }
    queue?.let { status ->
        Text("${status.state} · ${status.queue.size}", color = Ink.Muted)
        LazyColumn(Modifier.heightIn(max = 200.dp)) {
            items(status.queue) { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${item.mangaTitle} · ${item.chapterName} · ${item.state}", Modifier.weight(1f), color = Ink.Text)
                    TextButton(enabled = !busy, onClick = {
                        runAction { queue = repo.dequeueChapter(serverId, item.chapterRemoteId) }
                    }) { Text(t("Dequeue", "Quitar de la cola")) }
                }
            }
        }
        if (status.queue.isNotEmpty()) {
            TextButton(enabled = !busy, onClick = { runAction { queue = repo.controlQueue(serverId, !status.isRunning) } }) {
                Text(if (status.isRunning) t("Pause", "Pausar") else t("Resume", "Reanudar"))
            }
            ConfirmDownloadRemoval(t("Clear queue", "Vaciar cola"), t("Remove all queued downloads on Suwayomi?", "¿Quitar todas las descargas en cola de Suwayomi?")) {
                queue = repo.controlQueue(serverId, null)
            }
        }
    }
    DesktopActionRow(t("Trigger server library update", "Actualizar biblioteca en el servidor"), Symbols.Updates, shelf?.name ?: t("All shelves", "Todas las estanterías")) {
        runAction {
            repo.triggerLibraryUpdate(serverId, shelf?.id)
            message = tr("Update requested", "Actualización solicitada")
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, color = Ink.Muted) }
}

@Composable
internal fun ConfirmDownloadRemoval(label: String, detail: String, remove: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    DesktopActionRow(label, Symbols.Delete, tint = Ink.Error) { if (!busy) confirm = true }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it, color = Ink.Error) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(label) }, text = { Text(detail) }, confirmButton = {
        TextButton(onClick = {
            confirm = false
            error = null
            busy = true
            scope.launch {
                try {
                    runCatching { remove() }.onFailure { error = it.message }
                } finally { busy = false }
            }
        }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
    }, dismissButton = { TextButton(onClick = { confirm = false }) { Text(t("Cancel", "Cancelar")) } })
}
