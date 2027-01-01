package app.dandelion.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.*
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.localmanga.LocalExtensionRepo
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.network.SuwayomiServerDownloadStatus
import app.dandelion.reader.reader.ReaderSlimSlider
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private typealias ChangeSettings = ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit

@Composable
internal fun BookReadingSettings(p: DesktopAppPreferences, change: ChangeSettings) {
    DesktopSettingsSwitchRow(t("Tap zones", "Zonas táctiles"), t("Click the page edges to turn pages", "Pulsa los bordes para pasar página"), p.pdfTapZones) { v -> change { it.copy(pdfTapZones = v) } }
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
    DesktopSettingsSwitchRow(t("Crop white margins", "Recortar márgenes blancos"), t("Trim empty page borders while reading", "Recorta los bordes vacíos de la página al leer"), p.cropMargins) { v -> change { it.copy(cropMargins = v) } }
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
    DesktopSettingsSwitchRow(t("Double-page on wide windows", "Doble página en ventanas anchas"), t("Pair pages in paged modes", "Empareja páginas en los modos paginados"), p.pdfDoublePageAutoWide) { v -> change { it.copy(pdfDoublePageAutoWide = v) } }
    if (p.mode == ReadingMode.DOUBLE_PAGE || p.pdfDoublePageAutoWide) {
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
        DesktopSettingsSwitchRow(t("Right-to-left spreads", "Doble página de derecha a izquierda"), t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"), p.pdfDoublePageRtl) { v -> change { it.copy(pdfDoublePageRtl = v) } }
    }
}

/**
 * Manga reading settings placed in the Reading category of Editorial Folio:
 * live canvas preview → mode picker → reader background → dimming → toggles & sliders.
 */
@Composable
internal fun MangaReadingSettings(p: DesktopAppPreferences, change: ChangeSettings) {
    val lang = LocalAppLanguage.current
    DesktopMangaReadingPreview(
        mode = p.mangaReaderMode,
        background = p.mangaReaderBackground,
        dimming = p.mangaDimming,
        rtlSpreads = p.mangaDoublePageRtl,
        webtoonSidePadding = p.mangaWebtoonSidePadding,
        miniHud = p.readerMiniHud,
    )

    Spacer(Modifier.height(20.dp))
    DesktopSettingsEyebrow(t("Fallback reader mode", "Modo de lectura alternativo"))
    Spacer(Modifier.height(8.dp))
    CleanSegmentedTray(
        MangaReaderMode.entries,
        p.mangaReaderMode,
        { SharedLabels.mangaReaderMode(it.name, lang) },
        { mode -> change { it.copy(mangaReaderMode = mode) } },
        Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        t(
            "Manhwa and Manhua use Webtoon. Manga reads right to left. Series overrides take priority.",
            "Manhwa y Manhua usan Webtoon. Manga se lee de derecha a izquierda. Los ajustes de cada serie tienen prioridad.",
        ),
        color = Ink.Muted,
        style = MaterialTheme.typography.bodySmall,
    )

    Spacer(Modifier.height(20.dp))
    DesktopSettingsEyebrow(t("Reader background", "Fondo del lector"))
    Spacer(Modifier.height(8.dp))
    DesktopMangaBackgroundPicker(p.mangaReaderBackground) { bg -> change { it.copy(mangaReaderBackground = bg) } }

    Spacer(Modifier.height(20.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
        if (p.mangaDimming > 0.005f) {
            Text(
                t("Reset", "Restablecer"),
                color = Ink.Muted,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { change { it.copy(mangaDimming = 0f) } }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text("${(p.mangaDimming * 100).roundToInt()}%", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
    }
    Spacer(Modifier.height(6.dp))
    ReaderSlimSlider(
        value = p.mangaDimming,
        valueRange = 0f..0.7f,
        onValueChange = { v -> change { it.copy(mangaDimming = v) } },
    )

    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

    DesktopSettingsEyebrow(t("Behavior & comfort", "Comportamiento y comodidad"))
    Spacer(Modifier.height(6.dp))
    DesktopSettingsSwitchRow(
        t("Right-to-left spreads", "Doble página de derecha a izquierda"),
        t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"),
        p.mangaDoublePageRtl,
    ) { v -> change { it.copy(mangaDoublePageRtl = v) } }
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
    DesktopSettingsSwitchRow(
        t("Keep screen awake", "Mantener la pantalla encendida"),
        t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"),
        p.keepAwake,
    ) { v -> change { it.copy(keepAwake = v) } }
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
    DesktopSettingsSwitchRow(
        t("Incognito mode", "Modo incógnito"),
        if (p.mangaLocalMode) t("Pause reading history while browsing and reading", "Pausa el historial de lectura al explorar y leer")
        else t("Pause reading history and Suwayomi progress sync", "Pausa el historial y la sincronización del progreso con Suwayomi"),
        p.mangaIncognito,
    ) { v -> change { it.copy(mangaIncognito = v) } }
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
    DesktopSettingsSwitchRow(
        t("New chapter notifications", "Notificaciones de nuevos capítulos"),
        if (p.mangaLocalMode) t("Check installed sources periodically for new chapters", "Comprueba tus fuentes instaladas periódicamente en busca de nuevos capítulos")
        else t("Check Suwayomi periodically for new chapters", "Comprueba Suwayomi periódicamente en busca de capítulos nuevos"),
        p.mangaNotifyNewChapters,
    ) { v -> change { it.copy(mangaNotifyNewChapters = v) } }

    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

    DesktopSettingsEyebrow(t("Performance & layout", "Rendimiento y diseño"))
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(t("Preload pages", "Páginas para precargar"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
        Text("${p.mangaPreloadPages}", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
    }
    Spacer(Modifier.height(6.dp))
    ReaderSlimSlider(
        value = p.mangaPreloadPages.toFloat(),
        valueRange = 1f..10f,
        onValueChange = { v -> change { it.copy(mangaPreloadPages = v.roundToInt()) } },
    )
    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(t("Webtoon side padding", "Margen lateral de webtoon"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
        Text("${p.mangaWebtoonSidePadding} dp", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
    }
    Spacer(Modifier.height(6.dp))
    ReaderSlimSlider(
        value = p.mangaWebtoonSidePadding.toFloat(),
        valueRange = 0f..360f,
        onValueChange = { v -> change { it.copy(mangaWebtoonSidePadding = v.roundToInt()) } },
    )
}

@Composable
internal fun DesktopMangaBackgroundPicker(selected: MangaBackground, onSelect: (MangaBackground) -> Unit) {
    val palette = LocalAppPalette.current
    val lang = LocalAppLanguage.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        MangaBackground.entries.forEachIndexed { idx, bg ->
            val active = bg == selected
            val fill = mangaBackgroundColor(bg, palette)
            val ring = if (active) Ink.Accent else Ink.Line
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(bg) }
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(15.dp).clip(CircleShape).background(fill).border(1.2.dp, ring, CircleShape))
                    Spacer(Modifier.height(5.dp))
                    Text(
                        SharedLabels.mangaBackground(bg.name, lang),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Ink.Accent else Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (idx < MangaBackground.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
internal fun MangaLocalFilesSettings(
    comicLocalFolders: List<LocalFolderEntity>,
    onImportLocalComic: () -> Unit,
    onAddComicFolder: () -> Unit,
    onRemoveComicFolder: (String) -> Unit,
    onRescanComicFolders: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    var confirmRemoveComicFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }

    DesktopSettingsEyebrow(t("Local files & folders", "Archivos y carpetas locales"))
    Spacer(Modifier.height(6.dp))
    if (comicLocalFolders.isEmpty()) {
        Text(
            t(
                "Import individual CBZ, CBR, PDF, or EPUB comics, or add a folder to scan subfolders automatically when refreshing.",
                "Importa cómics CBZ, CBR, PDF o EPUB individuales, o añade una carpeta para escanear subcarpetas automáticamente al actualizar.",
            ),
            color = Ink.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(4.dp))
    } else {
        comicLocalFolders.forEachIndexed { idx, folder ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Folder, null, tint = Ink.Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(folder.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = folder.lastError ?: listOf(
                        LocalComicSupport.formatComicCount(folder.bookCount, lang),
                        folder.pathLabel,
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(
                        sub,
                        color = if (folder.lastError != null) Ink.Error else Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { app.dandelion.reader.desktop.WindowsPlatform.openInFileManager(java.io.File(folder.uri)) }) {
                    Icon(Symbols.Export, t("Open folder", "Abrir carpeta"), tint = Ink.Muted, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = { confirmRemoveComicFolder = folder }) {
                    Icon(Symbols.Delete, t("Remove folder", "Quitar carpeta"), tint = Ink.Muted, modifier = Modifier.size(17.dp))
                }
            }
            if (idx < comicLocalFolders.lastIndex) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
    }
    DesktopActionRow(
        t("Import local comic", "Importar cómic local"),
        Symbols.File,
        t("Open CBZ, CBR, PDF, or EPUB files from this computer", "Abre archivos CBZ, CBR, PDF o EPUB desde este ordenador"),
        onClick = onImportLocalComic,
    )
    DesktopActionRow(
        t("Add local comic folder", "Añadir carpeta local de cómics"),
        Symbols.FolderAdd,
        t("Scan a folder and subfolders for CBZ, CBR, PDF & EPUB", "Escanea una carpeta y subcarpetas con CBZ, CBR, PDF y EPUB"),
        onClick = onAddComicFolder,
    )
    if (comicLocalFolders.isNotEmpty()) {
        DesktopActionRow(
            t("Rescan comic folders", "Reescanear carpetas de cómics"),
            Symbols.Refresh,
            t("Also runs when clicking Refresh in Library", "También se ejecuta al pulsar Actualizar en la Biblioteca"),
            onClick = onRescanComicFolders,
        )
    }

    confirmRemoveComicFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { confirmRemoveComicFolder = null },
            containerColor = Ink.Surface,
            title = { Text(t("Remove comic folder?", "¿Quitar carpeta de cómics?")) },
            text = {
                Text(
                    t(
                        "Remove \"${folder.displayName}\" from Dandelion Reader? Comics from this folder will be removed from your library, while the original files on disk remain untouched.",
                        "¿Quitar \"${folder.displayName}\" de Dandelion Reader? Los cómics de esta carpeta se eliminarán de tu biblioteca, mientras los archivos originales en disco permanecerán intactos.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoveComicFolder = null
                        onRemoveComicFolder(folder.id)
                    },
                ) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveComicFolder = null }) { Text(t("Cancel", "Cancelar")) }
            },
        )
    }
}

@Composable
internal fun MangaLibraryAndSourcesSettings(
    p: DesktopAppPreferences,
    change: ChangeSettings,
    server: SuwayomiConnection?,
    categories: List<MangaCategoryEntity>,
    library: List<MangaSeriesWithCategories>,
    selectedShelf: Int?,
    repo: DesktopMangaRepository?,
    openServers: () -> Unit,
    localRepos: List<LocalExtensionRepo>,
    repoBusy: Boolean,
    repoError: String?,
    onAddLocalRepo: (String, () -> Unit) -> Unit,
    onRemoveLocalRepo: (String) -> Unit,
    onClearRepoError: () -> Unit,
) {
    DesktopSettingsEyebrow(t("Library & sources", "Biblioteca y fuentes"))
    Spacer(Modifier.height(4.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { change { it.copy(mangaLocalMode = !p.mangaLocalMode, mangaSelectedCategoryId = null) } }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopMangaModeIcon(
            localMode = p.mangaLocalMode,
            tint = if (p.mangaLocalMode) Ink.Accent else Ink.Muted,
            size = 20.dp,
            badgeRingColor = Ink.Background,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(t("Local mode", "Modo local"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(
                t(
                    "Run Mihon extensions directly on this computer without a Suwayomi server",
                    "Ejecuta extensiones Mihon directamente en este ordenador sin servidor Suwayomi",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
            )
        }
        DesktopSlimSwitch(
            checked = p.mangaLocalMode,
            onCheckedChange = { v -> change { it.copy(mangaLocalMode = v, mangaSelectedCategoryId = null) } },
        )
    }

    if (p.mangaLocalMode) {
        LocalRepoSettings(
            localRepos = localRepos,
            repoBusy = repoBusy,
            repoError = repoError,
            onAddLocalRepo = onAddLocalRepo,
            onRemoveLocalRepo = onRemoveLocalRepo,
            onClearRepoError = onClearRepoError,
        )
        if (repo != null) {
            ShelfSettings(p, change, categories, library, repo, localMode = true)
            LocalMangaRefreshAction(repo, categories.firstOrNull { it.id == selectedShelf })
        }
    } else {
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
        DesktopConnectionStatusRow(
            title = t("Manage Suwayomi servers", "Gestionar servidores Suwayomi"),
            subtitle = server?.let { "${it.displayName} · ${it.endpoint}" } ?: t("Not connected", "Sin conectar"),
            connected = server != null,
            icon = Symbols.Server,
            onClick = openServers,
        )
        if (server != null && repo != null) {
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
            DesktopSettingsSwitchRow(
                title = t("Update Suwayomi on refresh", "Actualizar Suwayomi al actualizar"),
                subtitle = if (p.mangaPullUpdatesServer) {
                    t("Updates sources on Suwayomi, then syncs your library", "Actualiza las fuentes en Suwayomi y luego sincroniza tu biblioteca")
                } else {
                    t("Only syncs your library with Suwayomi", "Solo sincroniza tu biblioteca con Suwayomi")
                },
                checked = p.mangaPullUpdatesServer,
            ) { v -> change { it.copy(mangaPullUpdatesServer = v) } }
            ShelfSettings(p, change, categories, library, repo, localMode = false)
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
            MangaServerActions(repo, server.id, categories.firstOrNull { it.id == selectedShelf })
        }
    }
}

@Composable
private fun LocalRepoSettings(
    localRepos: List<LocalExtensionRepo>,
    repoBusy: Boolean,
    repoError: String?,
    onAddLocalRepo: (String, () -> Unit) -> Unit,
    onRemoveLocalRepo: (String) -> Unit,
    onClearRepoError: () -> Unit,
) {
    var repoUrl by remember { mutableStateOf("") }
    val submit = {
        if (repoUrl.isNotBlank() && !repoBusy) onAddLocalRepo(repoUrl) { repoUrl = "" }
    }
    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
    DesktopSettingsEyebrow(t("Extension repositories", "Repositorios de extensiones"))
    Spacer(Modifier.height(6.dp))
    Text(
        t(
            "Add Mihon or Tachiyomi repository URLs (index.pb or index.min.json) to install sources locally.",
            "Añade URLs de repositorios Mihon o Tachiyomi (index.pb o index.min.json) para instalar fuentes localmente.",
        ),
        color = Ink.Muted,
        style = MaterialTheme.typography.bodySmall,
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopEditorialFormField(
            value = repoUrl,
            onValueChange = {
                repoUrl = it
                if (repoError != null) onClearRepoError()
            },
            label = t("Repository URL", "URL del repositorio"),
            placeholder = "https://…/index.pb",
            enabled = !repoBusy,
            isError = repoError != null,
            onSubmit = submit,
            modifier = Modifier.weight(1f),
        )
        Surface(
            onClick = submit,
            enabled = repoUrl.isNotBlank() && !repoBusy,
            shape = RoundedCornerShape(8.dp),
            color = if (repoUrl.isNotBlank() && !repoBusy) Ink.Accent else Ink.Raised,
            contentColor = if (repoUrl.isNotBlank() && !repoBusy) Ink.OnAccent else Ink.Muted,
            modifier = Modifier.height(38.dp),
        ) {
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                if (repoBusy) {
                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Ink.OnAccent)
                } else {
                    Text(t("Add", "Añadir"), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    repoError?.let {
        Spacer(Modifier.height(6.dp))
        Text(it, color = Ink.Error, style = MaterialTheme.typography.bodySmall)
    }
    if (localRepos.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        localRepos.forEach { r ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        t("${r.extensionCount} extensions · ${r.url}", "${r.extensionCount} extensiones · ${r.url}"),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { onRemoveLocalRepo(r.url) }) {
                    Icon(Symbols.Delete, t("Remove repository", "Eliminar repositorio"), tint = Ink.Muted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun LocalMangaRefreshAction(repo: DesktopMangaRepository, shelf: MangaCategoryEntity?) {
    val scope = rememberCoroutineScope()
    val status by repo.localUpdateStatus.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    DesktopActionRow(
        t("Check sources for updates", "Buscar novedades en fuentes"),
        Symbols.Updates,
        shelf?.name ?: t("All shelves", "Todas las estanterías"),
    ) {
        if (busy) return@DesktopActionRow
        busy = true
        message = null
        scope.launch {
            runCatching { repo.triggerLibraryUpdate(LOCAL_MANGA_SERVER_ID, shelf?.id) }
                .onSuccess { message = tr("Checked installed sources", "Fuentes instaladas comprobadas") }
                .onFailure { message = it.message }
            busy = false
        }
    }
    if (status.isRunning || busy) {
        if (status.totalJobs > 0) {
            Text(
                t("Checking sources · ${status.finishedJobs}/${status.totalJobs}", "Comprobando fuentes · ${status.finishedJobs}/${status.totalJobs}"),
                color = Ink.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            LinearProgressIndicator(
                progress = { (status.finishedJobs.toFloat() / status.totalJobs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    message?.let { Text(it, color = Ink.Muted, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun ShelfSettings(
    p: DesktopAppPreferences,
    change: ChangeSettings,
    categories: List<MangaCategoryEntity>,
    library: List<MangaSeriesWithCategories>,
    repo: DesktopMangaRepository,
    localMode: Boolean,
) {
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val counts = remember(library) { library.flatMap { it.categoryIds }.groupingBy { it }.eachCount() }
    val createShelf = {
        if (name.isNotBlank() && !creating) {
            creating = true
            scope.launch {
                repo.createCategory(name.trim()).onSuccess { name = "" }.onFailure { error = it.message }
                creating = false
            }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
    DesktopSettingsEyebrow(t("Shelves", "Estanterías"))
    Spacer(Modifier.height(4.dp))
    DesktopSettingsSwitchRow(t("Show “All” shelf", "Mostrar estantería «Todos»"), t("Combine all categories, including hidden shelves", "Combina todas las categorías, incluidas las ocultas"), p.mangaShowAllShelf) { v -> change { it.copy(mangaShowAllShelf = v) } }
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopEditorialFormField(
            value = name,
            onValueChange = { name = it.take(80); error = null },
            label = if (localMode) t("New local shelf", "Nueva estantería local") else t("New shelf on Suwayomi", "Nueva estantería en Suwayomi"),
            placeholder = t("Favorites", "Favoritos"),
            enabled = !creating,
            isError = error != null,
            onSubmit = createShelf,
            modifier = Modifier.weight(1f),
        )
        Surface(
            onClick = createShelf,
            enabled = name.isNotBlank() && !creating,
            shape = RoundedCornerShape(8.dp),
            color = if (name.isNotBlank() && !creating) Ink.Accent else Ink.Raised,
            contentColor = if (name.isNotBlank() && !creating) Ink.OnAccent else Ink.Muted,
            modifier = Modifier.height(38.dp),
        ) {
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(t("Create", "Crear"), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    error?.let {
        Spacer(Modifier.height(6.dp))
        Text(it, color = Ink.Error, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.height(14.dp))
    Text(
        t("Visible shelves on this computer", "Estanterías visibles en este ordenador"),
        style = MaterialTheme.typography.labelMedium,
        color = Ink.Muted,
    )
    Spacer(Modifier.height(4.dp))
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
