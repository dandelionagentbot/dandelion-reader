package app.dandelion.reader.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.OpenRouterConfigPanel
import app.dandelion.reader.ai.OpenRouterModel
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Clean flat Reading History view matching Android's `ReadingStatsSheet` —
 * no boxed pill cards around KPIs or individual session rows.
 */
@Composable
fun DesktopStatsView(
    sessions: List<ReadingSessionEntity>,
    onClearHistory: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    var filterMode by remember { mutableStateOf("all") }
    val filteredSessions = remember(sessions, filterMode) {
        when (filterMode) {
            "books" -> sessions.filter { !it.bookId.startsWith("manga:") && !it.bookId.startsWith("suw:") }
            "manga" -> sessions.filter { it.bookId.startsWith("manga:") || it.bookId.startsWith("suw:") }
            else -> sessions
        }
    }
    val summary = remember(filteredSessions, lang) { summarizeReadingHistory(filteredSessions, lang = lang) }
    val maxDay = remember(summary.daily) { summary.daily.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L }
    val todayKey = remember { localDayKey(System.currentTimeMillis()) }

    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        DesktopWorkspaceHeader(title = t("Reading history", "Historial de lectura"))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 780.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
            ) {
                // Editorial underline tab strip (All / Books / Manga) — zero pill clutter
                val allLabel = t("All", "Todo")
                val booksLabel = t("Books", "Libros")
                val mangaLabel = t("Manga", "Manga")
                DesktopUnderlineTabBar(
                    tabs = listOf(
                        DesktopUnderlineTab("all", allLabel),
                        DesktopUnderlineTab("books", booksLabel),
                        DesktopUnderlineTab("manga", mangaLabel),
                    ),
                    selectedKey = filterMode,
                    onSelect = { filterMode = it },
                    modifier = Modifier.fillMaxWidth(),
                )

            Spacer(Modifier.height(20.dp))

            // Single flat summary strip (matching Android ReadingStatsSheet — no borders!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.Raised.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(vertical = 18.dp, horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                FlatStatCell(formatReadingDuration(summary.totalDurationMs), t("Total time", "Tiempo total"), Modifier.weight(1f))
                FlatStatCell(if (summary.streakDays > 0) "${summary.streakDays}d" else "0d", t("Streak", "Racha"), Modifier.weight(1f))
                FlatStatCell(summary.totalPagesRead.toString(), t("Pages", "Páginas"), Modifier.weight(1f))
            }

            DesktopSectionLabel(t("Last 7 days", "Últimos 7 días"))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.Raised.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("This week", "Esta semana"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(formatReadingDuration(summary.weekDurationMs), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().height(126.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val maxBarHeight = 88.dp
                    summary.daily.forEach { day ->
                        val isToday = day.dayKey == todayKey
                        val frac = if (day.durationMs > 0L) (day.durationMs.toFloat() / maxDay.toFloat()).coerceIn(0.14f, 1f) else 0f
                        val barH = if (frac > 0f) maxBarHeight * frac else 5.dp
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            Box(Modifier.fillMaxWidth().height(maxBarHeight), contentAlignment = Alignment.BottomCenter) {
                                Box(
                                    modifier = Modifier
                                        .width(18.dp)
                                        .height(barH)
                                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                        .background(
                                            if (frac > 0f) (if (isToday) Ink.Accent else Ink.Accent.copy(alpha = 0.55f))
                                            else Ink.Line.copy(alpha = 0.7f),
                                        ),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                day.label,
                                color = if (isToday) Ink.Accent else Ink.Muted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }

            DesktopSectionLabel(t("Recent sessions", "Sesiones recientes"))
            if (summary.recentSessions.isEmpty()) {
                Text(
                    t(
                        "No reading sessions recorded yet. Open a PDF or manga chapter and read for a bit to start tracking your history.",
                        "Todavía no hay sesiones de lectura registradas. Abre un PDF o un capítulo de manga y lee un poco para empezar a registrar tu historial.",
                    ),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                summary.recentSessions.forEachIndexed { idx, s ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(s.bookTitle, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            val pagesText = if (s.pagesRead == 1) t("1 page", "1 página") else t("${s.pagesRead} pages", "${s.pagesRead} páginas")
                            Text("$pagesText · ${formatReadingDuration(s.durationMs)}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(formatLocalizedRelativeDate(s.endedAt, lang = lang), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (idx < summary.recentSessions.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
                Spacer(Modifier.height(14.dp))
                TextButton(
                    onClick = onClearHistory,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text(t("Clear reading history", "Borrar historial de lectura"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            }
        }
    }
}

@Composable
private fun FlatStatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Ink.Text, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(2.dp))
        Text(label, color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Clean flat Settings view matching Android's `SettingsSheet` —
 * typography, flat section headings, hairline dividers, and Android's exact Mode/Page/Theme pickers.
 * Zero pill/card containers dividing sections.
 */
@Composable
fun DesktopSettingsView(
    preferences: DesktopAppPreferences,
    paths: DesktopPaths,
    activeCalibre: Connection?,
    shelfmarkConnection: ShelfmarkConnection?,
    activeSuwayomi: SuwayomiConnection?,
    openRouterConfig: OpenRouterConfig = OpenRouterConfig(),
    onSaveOpenRouter: (OpenRouterConfig) -> Unit = {},
    onClearOpenRouter: () -> Unit = {},
    initialShowOpenRouterDialog: Boolean = false,
    initialOpenRouterModelsOverride: List<OpenRouterModel>? = null,
    updateState: AppUpdateState = AppUpdateState.Idle,
    onCheckForUpdates: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onUpdatePreferences: ((DesktopAppPreferences) -> DesktopAppPreferences) -> Unit,
    onOpenLeftColumnCustomizer: () -> Unit,
    onOpenServers: () -> Unit,
    onImportPdf: () -> Unit,
    bookLocalFolders: List<LocalFolderEntity> = emptyList(),
    onAddBookFolder: () -> Unit = {},
    onRemoveBookFolder: (String) -> Unit = {},
    onRescanBookFolders: () -> Unit = {},
    mangaLocalFolders: List<LocalFolderEntity> = emptyList(),
    onImportLocalComic: () -> Unit = {},
    onAddComicFolder: () -> Unit = {},
    onRemoveComicFolder: (String) -> Unit = {},
    onRescanComicFolders: () -> Unit = {},
    initialScrollPx: Int = 0,
    onOpenHistory: () -> Unit = {},
    onOpenShelfmark: () -> Unit = onOpenServers,
    categories: List<MangaCategoryEntity> = emptyList(),
    mangaLibrary: List<MangaSeriesWithCategories> = emptyList(),
    selectedShelf: Int? = null,
    mangaRepo: DesktopMangaRepository? = null,
    localRepos: List<app.dandelion.reader.localmanga.LocalExtensionRepo> = emptyList(),
    repoBusy: Boolean = false,
    repoError: String? = null,
    onAddLocalRepo: (String, () -> Unit) -> Unit = { _, _ -> },
    onRemoveLocalRepo: (String) -> Unit = {},
    onClearRepoError: () -> Unit = {},
    removableBooks: List<LibraryBook> = emptyList(),
    onRemoveBooks: suspend (List<LibraryBook>) -> Unit = {},
) {
    val manga = preferences.appMode == AppMode.MANGA
    val folder = if (manga) paths.mangaDownloadDir else paths.booksDownloadDir
    val scroll = key(manga, initialScrollPx) { rememberScrollState(initialScrollPx) }
    var showOpenRouterDialog by remember { mutableStateOf(initialShowOpenRouterDialog) }
    var confirmRemoveBookFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }
    Box(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        DesktopWorkspaceHeader(
            title = if (manga) t("Manga settings", "Ajustes de manga") else t("Book settings", "Ajustes de libros"),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
            ) {
                // 1. Reading (identical top-level structure in Books and Manga modes)
                if (manga) {
                    MangaReadingSettings(preferences, onUpdatePreferences)
                } else {
                    DesktopSectionLabel(t("Reading", "Lectura"), topPadding = 22.dp)
                    Text(t("Default reading mode", "Modo de lectura predeterminado"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    DesktopModePicker(preferences.mode) { m -> onUpdatePreferences { it.copy(mode = m) } }
                    Spacer(Modifier.height(18.dp))
                    Text(t("Page appearance", "Apariencia de la página"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    DesktopPageThemePicker(preferences.pageTheme) { pt -> onUpdatePreferences { it.copy(pageTheme = pt) } }

                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                        Text("${(preferences.pdfDimming * 100).roundToInt()}%", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Slider(
                        value = preferences.pdfDimming,
                        onValueChange = { v -> onUpdatePreferences { it.copy(pdfDimming = v) } },
                        valueRange = 0f..0.7f,
                    )

                    Spacer(Modifier.height(4.dp))
                    BookReadingSettings(preferences, onUpdatePreferences)
                    DesktopSettingsSwitchRow(
                        t("Keep screen awake", "Mantener la pantalla encendida"),
                        t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"),
                        preferences.keepAwake,
                    ) { v -> onUpdatePreferences { it.copy(keepAwake = v) } }
                }

                Spacer(Modifier.height(6.dp))
                DesktopActionRow(t("Reading statistics & history", "Estadísticas e historial de lectura"), Symbols.History, onClick = onOpenHistory)
                HorizontalDivider(Modifier.padding(top = 12.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                // 2. Local files & folders (exact same position and structure in Books and Manga modes)
                if (manga) {
                    MangaLocalFilesSettings(
                        comicLocalFolders = mangaLocalFolders,
                        onImportLocalComic = onImportLocalComic,
                        onAddComicFolder = onAddComicFolder,
                        onRemoveComicFolder = onRemoveComicFolder,
                        onRescanComicFolders = onRescanComicFolders,
                    )
                } else {
                    DesktopSectionLabel(t("Local files & folders", "Archivos y carpetas locales"))
                    val folderLang = LocalAppLanguage.current
                    if (bookLocalFolders.isEmpty()) {
                        Text(
                            t(
                                "Import individual PDF or EPUB files, or add a folder to scan subfolders automatically when refreshing.",
                                "Importa archivos PDF o EPUB individuales, o añade una carpeta para escanear subcarpetas automáticamente al actualizar.",
                            ),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(4.dp))
                    } else {
                        bookLocalFolders.forEach { f ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Symbols.Folder, null, tint = Ink.Accent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = f.lastError ?: listOf(
                                        LocalFolderSupport.formatBookCount(f.bookCount, folderLang),
                                        f.pathLabel,
                                    ).filter { it.isNotBlank() }.joinToString(" · ")
                                    Text(
                                        sub,
                                        color = if (f.lastError != null) Ink.Error else Ink.Muted,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { WindowsPlatform.openInFileManager(java.io.File(f.uri)) }) {
                                    Icon(Symbols.Export, t("Open folder", "Abrir carpeta"), tint = Ink.Muted, modifier = Modifier.size(17.dp))
                                }
                                IconButton(onClick = { confirmRemoveBookFolder = f }) {
                                    Icon(Symbols.Delete, t("Remove folder", "Quitar carpeta"), tint = Ink.Muted, modifier = Modifier.size(17.dp))
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                    }
                    DesktopActionRow(
                        t("Import local book", "Importar libro local"),
                        Symbols.File,
                        t("Open PDF or EPUB files from this computer", "Abre archivos PDF o EPUB desde este ordenador"),
                        onClick = onImportPdf,
                    )
                    DesktopActionRow(
                        t("Add local folder", "Añadir carpeta local"),
                        Symbols.FolderAdd,
                        t("Scan a folder and subfolders for PDFs & EPUBs", "Escanea una carpeta y subcarpetas con PDF y EPUB"),
                        onClick = onAddBookFolder,
                    )
                    if (bookLocalFolders.isNotEmpty()) {
                        DesktopActionRow(
                            t("Rescan local folders", "Reescanear carpetas locales"),
                            Symbols.Refresh,
                            t("Also runs when clicking Refresh alongside Calibre-Web", "También se ejecuta al pulsar Actualizar junto con Calibre-Web"),
                            onClick = onRescanBookFolders,
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                // 3. Library & sources (exact same position in Books and Manga modes)
                if (manga) {
                    key(if (preferences.mangaLocalMode) app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID else activeSuwayomi?.id) {
                        MangaLibraryAndSourcesSettings(
                            p = preferences,
                            change = onUpdatePreferences,
                            server = activeSuwayomi,
                            categories = categories,
                            library = mangaLibrary,
                            selectedShelf = selectedShelf,
                            repo = mangaRepo,
                            openServers = onOpenServers,
                            localRepos = localRepos,
                            repoBusy = repoBusy,
                            repoError = repoError,
                            onAddLocalRepo = onAddLocalRepo,
                            onRemoveLocalRepo = onRemoveLocalRepo,
                            onClearRepoError = onClearRepoError,
                        )
                    }
                } else {
                    DesktopSectionLabel(t("Library & sources", "Biblioteca y fuentes"))
                    DesktopActionRow(t("Manage Calibre servers", "Gestionar servidores Calibre"), Symbols.Server, activeCalibre?.displayName, onClick = onOpenServers)
                    DesktopActionRow(t("Configure Shelfmark", "Configurar Shelfmark"), Symbols.Browse, shelfmarkConnection?.displayName, onClick = onOpenShelfmark)
                    DesktopSettingsSwitchRow(t("PDF & EPUB only", "Solo PDF y EPUB"), t("Hide formats that cannot be opened here", "Oculta formatos que no se pueden abrir aquí"), preferences.bookHideNonPdf) { v -> onUpdatePreferences { it.copy(bookHideNonPdf = v) } }
                }
                HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

            // 4. Downloads (Documents\DandelionReader)
            DesktopSectionLabel(t("Downloads", "Descargas"))
            Text(folder.absolutePath, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            DesktopActionRow(t("Open downloads folder", "Abrir carpeta de descargas"), Symbols.Export) {
                WindowsPlatform.openInFileManager(folder)
            }
            if (!manga && removableBooks.isNotEmpty()) {
                ConfirmDownloadRemoval(t("Remove downloaded PDFs", "Eliminar PDF descargados"),
                    t("Keep imported PDFs and reading progress.", "Se conservarán los PDF importados y el progreso de lectura.")) { onRemoveBooks(removableBooks) }
            }
            if (manga && mangaRepo != null) {
                if (preferences.mangaLocalMode) {
                    ConfirmDownloadRemoval(
                        t("Remove local chapter downloads", "Eliminar capítulos descargados localmente"),
                        t(
                            "Remove downloaded chapters on this computer? Your local library and reading progress will be kept.",
                            "¿Eliminar los capítulos descargados en este ordenador? Se conservarán tu biblioteca local y tu progreso de lectura.",
                        ),
                    ) { mangaRepo.removeLocalDownloads(app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID) }
                } else if (activeSuwayomi != null) {
                    key(activeSuwayomi.id) {
                        val host = activeSuwayomi.displayName
                        ConfirmDownloadRemoval(
                            t("Remove local chapter downloads", "Eliminar capítulos descargados localmente"),
                            t("Remove chapters from $host on this computer? Server copies will be kept.",
                                "¿Eliminar de este ordenador los capítulos de $host? Se conservarán las copias del servidor."),
                        ) { mangaRepo.removeLocalDownloads(activeSuwayomi.id) }
                        ConfirmDownloadRemoval(
                            t("Remove downloads on Suwayomi", "Eliminar descargas de Suwayomi"),
                            t("Delete every downloaded chapter on $host for all users? This cannot be undone. Local copies will be kept.",
                                "¿Eliminar todos los capítulos descargados en $host para todos los usuarios? No se puede deshacer. Se conservarán las copias locales."),
                        ) { mangaRepo.removeServerDownloads(activeSuwayomi.id) }
                    }
                }
            }

            HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

            // 3. Left column configuration
            DesktopSectionLabel(t("Left column", "Columna izquierda"))
            val lang = LocalAppLanguage.current
            val sidebarSummary = if (preferences.sidebarCollapsed) {
                t("Icon Rail (68dp)", "Barra de iconos (68dp)")
            } else if (preferences.leftSidebarWidthDp != null) {
                t("Custom (${preferences.effectiveLeftSidebarWidthDp}dp)", "Personalizado (${preferences.effectiveLeftSidebarWidthDp}dp)")
            } else {
                "${SharedLabels.desktopSidebarWidth(preferences.sidebarWidthPreset.name, lang)} (${preferences.sidebarWidthPreset.widthDp}dp)"
            }
            DesktopActionRow(t("Customize left column", "Personalizar columna izquierda"), Symbols.Edit, sidebarSummary, onClick = onOpenLeftColumnCustomizer)

            HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

            // 4. AI Assistant (OpenRouter — Books mode only)
            if (!manga) {
                DesktopSectionLabel(t("AI Assistant", "Asistente IA"))
                if (openRouterConfig.isConfigured) {
                    Text(openRouterConfig.displayModel, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                    Text(openRouterConfig.modelSlug, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    DesktopActionRow(
                        t("Edit OpenRouter model & key", "Editar modelo y clave de OpenRouter"),
                        Symbols.Sparkle,
                        onClick = { showOpenRouterDialog = true },
                    )
                } else {
                    Text(
                        t(
                            "Connect OpenRouter to explain passages, attach native PDF pages, run Python, and search the web.",
                            "Conecta OpenRouter para explicar pasajes, adjuntar páginas PDF nativas, ejecutar Python y buscar en la web.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    DesktopActionRow(
                        t("Configure OpenRouter", "Configurar OpenRouter"),
                        Symbols.Sparkle,
                        onClick = { showOpenRouterDialog = true },
                    )
                }

                HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
            }

            // 5. Global settings (exact Android AppThemePicker, Language picker & wording)
            DesktopSectionLabel(t("Global settings", "Ajustes globales"))
            Text(t("App theme", "Tema de la aplicación"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            DesktopAppThemePicker(preferences.appTheme) { theme -> onUpdatePreferences { it.copy(appTheme = theme) } }
            Spacer(Modifier.height(14.dp))
            Text(t("Language", "Idioma"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            CleanSegmentedTray(
                options = AppLanguage.entries,
                selected = preferences.appLanguage,
                labelOf = { it.nativeLabel },
                onSelect = { selectedLang -> onUpdatePreferences { it.copy(appLanguage = selectedLang) } },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Text(t("Reading progress bar position", "Posición de la barra de progreso"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            app.dandelion.reader.reader.ReaderProgressBarPositionPicker(
                selected = preferences.readerProgressBarPosition,
                onSelect = { pos -> onUpdatePreferences { it.copy(readerProgressBarPosition = pos) } },
            )
            Spacer(Modifier.height(12.dp))
            DesktopSettingsSwitchRow(
                t("Always-on mini-HUD", "Mini-HUD siempre visible"),
                t("Show subtle page, clock, and battery strip while reading", "Muestra una discreta barra con la página, el reloj y la batería al leer"),
                preferences.readerMiniHud,
            ) { v -> onUpdatePreferences { it.copy(readerMiniHud = v) } }
            DesktopCheckForUpdatesRow(
                state = updateState,
                currentVersion = BuildConfig.VERSION_NAME,
                onCheck = onCheckForUpdates,
                onInstall = onInstallUpdate,
            )

            HorizontalDivider(Modifier.padding(top = 14.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

            // 6. About
            DesktopSectionLabel(t("About", "Acerca de"))
            val platformLabel = when {
                DesktopPaths.isWindows -> t("Windows Desktop", "Escritorio de Windows")
                DesktopPaths.isMac -> t("macOS Desktop", "Escritorio de macOS")
                else -> t("Linux Desktop", "Escritorio de Linux")
            }
            Text("Dandelion Reader", style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(t("Version ${BuildConfig.VERSION_NAME} · $platformLabel", "Versión ${BuildConfig.VERSION_NAME} · $platformLabel"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (showOpenRouterDialog) {
        DesktopOpenRouterConfigDialog(
            config = openRouterConfig,
            onSave = onSaveOpenRouter,
            onClear = onClearOpenRouter,
            onDismiss = { showOpenRouterDialog = false },
            initialModelsOverride = initialOpenRouterModelsOverride,
        )
    }
    confirmRemoveBookFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { confirmRemoveBookFolder = null },
            containerColor = Ink.Surface,
            title = { Text(t("Remove local folder?", "¿Quitar carpeta local?")) },
            text = {
                Text(
                    t(
                        "Stops scanning \"${folder.displayName}\" on refresh and removes its books from Dandelion Reader. Your original files on disk are never deleted and reading progress is kept.",
                        "Deja de escanear \"${folder.displayName}\" al actualizar y quita sus libros de Dandelion Reader. Tus archivos originales nunca se eliminan y tu progreso de lectura se conserva.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveBookFolder = null
                    onRemoveBookFolder(folder.id)
                }) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveBookFolder = null }) { Text(t("Cancel", "Cancelar")) }
            },
        )
    }
    }
}

@Composable
fun DesktopOpenRouterConfigDialog(
    config: OpenRouterConfig,
    onSave: (OpenRouterConfig) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    initialModelsOverride: List<OpenRouterModel>? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Ink.Surface,
            border = BorderStroke(0.75.dp, Ink.Line),
            shadowElevation = 18.dp,
            modifier = Modifier
                .widthIn(min = 440.dp, max = 560.dp)
                .fillMaxWidth(0.92f)
                .clickable(enabled = false) {},
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 22.dp, vertical = 18.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Symbols.Sparkle, null, tint = Ink.Accent, modifier = Modifier.size(18.dp))
                    Text(
                        text = t("OpenRouter AI Assistant", "Asistente IA OpenRouter"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink.Text,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = Ink.Line.copy(alpha = 0.55f),
                    thickness = 0.5.dp,
                )
                OpenRouterConfigPanel(
                    currentConfig = config,
                    onSave = onSave,
                    onClear = onClear,
                    onDismiss = onDismiss,
                    initialModelsOverride = initialModelsOverride,
                    securityHint = if (DesktopPaths.isWindows) {
                        t("Encrypted locally with Windows DPAPI.", "Cifrada localmente con Windows DPAPI.")
                    } else {
                        t("Encrypted locally with AES-256-GCM.", "Cifrada localmente con AES-256-GCM.")
                    },
                )
            }
        }
    }
}

@Composable
fun DesktopCheckForUpdatesRow(
    state: AppUpdateState,
    currentVersion: String,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
) {
    val subtitle = when (state) {
        AppUpdateState.Idle -> t("Version $currentVersion · Click to check", "Versión $currentVersion · Haz clic para comprobar")
        AppUpdateState.Checking -> t("Checking GitHub releases…", "Buscando versiones en GitHub…")
        is AppUpdateState.UpToDate -> t("Up to date (v${state.currentVersion})", "Al día (v${state.currentVersion})")
        is AppUpdateState.UpdateAvailable -> t("v${state.release.version} available · Click cloud to update", "v${state.release.version} disponible · Haz clic en la nube para actualizar")
        is AppUpdateState.Downloading -> t("Downloading v${state.release.version}… ${(state.progress * 100f).roundToInt()}%", "Descargando v${state.release.version}… ${(state.progress * 100f).roundToInt()}%")
        is AppUpdateState.Installing -> state.status
        is AppUpdateState.NeedsPermission -> state.message
        is AppUpdateState.Error -> state.message
    }
    val subtitleColor = when (state) {
        is AppUpdateState.UpdateAvailable,
        is AppUpdateState.Downloading,
        is AppUpdateState.Installing,
        -> Ink.Accent
        is AppUpdateState.NeedsPermission -> Ink.Warm
        is AppUpdateState.Error -> Ink.Error
        else -> Ink.Muted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .then(
                    if (!state.isBusy) {
                        Modifier
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onCheck)
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = 4.dp)
                .padding(end = 12.dp),
        ) {
            Text(t("Check for updates", "Buscar actualizaciones"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DesktopUpdateCloudButton(
            state = state,
            onClick = onInstall,
        )
    }
}

@Composable
fun DesktopUpdateCloudButton(
    state: AppUpdateState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = Ink.Accent
    val line = Ink.Line
    val raised = Ink.Raised
    val muted = Ink.Muted

    val ringProgress = state.ringProgress
    val animatedRing by animateFloatAsState(
        targetValue = ringProgress ?: 0f,
        animationSpec = tween(durationMillis = 180, easing = LinearEasing),
        label = "desktopUpdateRingProgress",
    )

    val checkingRotation = if (state is AppUpdateState.Checking) {
        val infinite = rememberInfiniteTransition(label = "desktopUpdateCheckSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "desktopUpdateCheckAngle",
        ).value
    } else 0f

    val canClick = state.canStartUpdate
    val iconTint = when {
        ringProgress != null || canClick -> accent
        state is AppUpdateState.Checking -> muted.copy(alpha = 0.72f)
        else -> muted.copy(alpha = 0.42f)
    }
    val description = when {
        canClick -> t("Download and install update", "Descargar e instalar actualización")
        ringProgress != null -> t("Updating application", "Actualizando aplicación")
        state is AppUpdateState.Checking -> t("Checking for updates", "Buscando actualizaciones")
        else -> t("No update available", "No hay actualizaciones disponibles")
    }

    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .then(
                if (canClick) {
                    Modifier
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 2.6.dp.toPx()
            val inset = strokePx / 2f + 1.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            val topLeft = Offset(inset, inset)

            when {
                ringProgress != null -> {
                    drawCircle(color = accent.copy(alpha = 0.10f), radius = size.minDimension / 2f - 1.dp.toPx())
                    drawArc(
                        color = line.copy(alpha = 0.75f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = (animatedRing.coerceIn(0f, 1f) * 360f).coerceAtLeast(6f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
                state is AppUpdateState.Checking -> {
                    drawCircle(color = raised.copy(alpha = 0.75f), radius = size.minDimension / 2f - 1.dp.toPx())
                    drawArc(
                        color = line.copy(alpha = 0.55f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = accent.copy(alpha = 0.75f),
                        startAngle = checkingRotation - 90f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                canClick -> {
                    drawCircle(color = accent.copy(alpha = 0.14f), radius = size.minDimension / 2f - 1.dp.toPx())
                    drawArc(
                        color = accent.copy(alpha = 0.45f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
                else -> {
                    drawCircle(color = raised.copy(alpha = 0.65f), radius = size.minDimension / 2f - 1.dp.toPx())
                    drawArc(
                        color = line.copy(alpha = 0.55f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }
        Icon(
            imageVector = Symbols.CloudUpdate,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = iconTint,
        )
    }
}

@Composable
private fun DesktopModePicker(selected: ReadingMode, onSelect: (ReadingMode) -> Unit) {
    val lang = LocalAppLanguage.current
    CleanSegmentedTray(
        options = ReadingMode.entries,
        selected = selected,
        labelOf = { SharedLabels.readingMode(it.name, lang) },
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DesktopPageThemePicker(selected: PageTheme, onSelect: (PageTheme) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Ink.Raised, RoundedCornerShape(12.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PageTheme.entries.forEach { theme ->
            val active = theme == selected
            val fill = when (theme) {
                PageTheme.ORIGINAL -> Color(0xFFF3F3EE)
                PageTheme.SEPIA -> Color(0xFFEBD9B7)
                PageTheme.DARK -> Color(0xFF1C2224)
                PageTheme.NIGHT -> Color(0xFF0A0B0C)
            }
            val ring = if (active) Ink.Accent else if (theme == PageTheme.NIGHT) Ink.Warm.copy(alpha = 0.65f) else Ink.Line
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) Ink.Accent.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(15.dp).clip(CircleShape).background(fill).border(1.2.dp, ring, CircleShape))
                    Spacer(Modifier.height(4.dp))
                    Text(theme.localizedLabel(), style = MaterialTheme.typography.labelSmall, color = if (active) Ink.Accent else Ink.Muted)
                }
            }
        }
    }
}

@Composable
private fun DesktopAppThemePicker(selected: AppTheme, onSelect: (AppTheme) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Ink.Raised, RoundedCornerShape(12.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppTheme.entries.forEach { theme ->
            val active = theme == selected
            val p = paletteFor(theme)
            val ring = if (active) Ink.Accent else p.line
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) Ink.Accent.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 9.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(16.dp).clip(CircleShape).background(p.background).border(1.4.dp, ring, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(p.accent))
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        theme.localizedLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) Ink.Accent else Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DesktopSettingsSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun DesktopServersView(
    initialTab: String,
    calibreServers: List<Connection>,
    activeCalibre: Connection?,
    shelfmarkConnection: ShelfmarkConnection?,
    suwayomiServers: List<SuwayomiConnection>,
    activeSuwayomi: SuwayomiConnection?,
    onSaveCalibre: suspend (String, String, String, String, Boolean) -> Result<Unit>,
    onTestCalibre: (suspend (String, String, String, Boolean) -> Result<Unit>)? = null,
    onSelectCalibre: (String) -> Unit,
    onRemoveCalibre: (String) -> Unit,
    onSaveShelfmark: suspend (String, String, String, Boolean) -> Result<Unit>,
    onTestShelfmark: (suspend (String, String, Boolean) -> Result<Unit>)? = null,
    onClearShelfmark: () -> Unit,
    onSaveSuwayomi: suspend (String, String, SuwayomiAuthMode, String, String, String, Boolean) -> Result<Unit>,
    onTestSuwayomi: (suspend (String, SuwayomiAuthMode, String, String, String, Boolean) -> Result<Unit>)? = null,
    onSelectSuwayomi: (String) -> Unit,
    onRemoveSuwayomi: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val normalizedInitialTab = remember(initialTab) {
        when (initialTab) {
            "Calibre-Web", "Shelfmark", "Suwayomi-Server" -> initialTab
            else -> "Calibre-Web"
        }
    }
    var tab by remember(normalizedInitialTab) { mutableStateOf(normalizedInitialTab) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        DesktopWorkspaceHeader(title = t("Servers", "Servidores"))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                DesktopUnderlineTabBar(
                    tabs = listOf(
                        DesktopUnderlineTab("Calibre-Web", "Calibre-Web"),
                        DesktopUnderlineTab("Shelfmark", "Shelfmark"),
                        DesktopUnderlineTab("Suwayomi-Server", "Suwayomi-Server"),
                    ),
                    selectedKey = tab,
                    onSelect = { tab = it; statusMsg = null; errorMsg = null },
                    modifier = Modifier.fillMaxWidth(),
                )

                when (tab) {
                    "Calibre-Web" -> {
                        var url by remember(activeCalibre?.id) { mutableStateOf(activeCalibre?.endpoint.orEmpty()) }
                        var name by remember(activeCalibre?.id) { mutableStateOf(activeCalibre?.name.orEmpty()) }
                        var user by remember(activeCalibre?.id) { mutableStateOf(activeCalibre?.username.orEmpty()) }
                        var pass by remember(activeCalibre?.id) { mutableStateOf(activeCalibre?.password.orEmpty()) }
                        var allowHttp by remember(activeCalibre?.id) { mutableStateOf(activeCalibre?.allowHttp ?: false) }

                        val connectAction: () -> Unit = {
                            if (!busy && url.isNotBlank()) {
                                scope.launch {
                                    busy = true; statusMsg = null; errorMsg = null
                                    onSaveCalibre(name, url, user, pass, allowHttp)
                                        .onSuccess { statusMsg = tr("Connected & synced Calibre-Web.", "Conectado y sincronizado con Calibre-Web.") }
                                        .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                    busy = false
                                }
                            }
                        }

                        DesktopSectionLabel("Calibre-Web OPDS", topPadding = 4.dp)
                        DesktopEditorialFormField(
                            value = url,
                            onValueChange = { url = it },
                            label = t("Server URL", "URL del servidor"),
                            placeholder = "https://books.example.com",
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopEditorialFormField(
                            value = name,
                            onValueChange = { name = it },
                            label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                            placeholder = t("Home Calibre", "Calibre de casa"),
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            DesktopEditorialFormField(
                                value = user,
                                onValueChange = { user = it },
                                label = t("Username (optional for open OPDS)", "Usuario (opcional en OPDS abierto)"),
                                placeholder = "reader",
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            )
                            DesktopEditorialFormField(
                                value = pass,
                                onValueChange = { pass = it },
                                label = t("Password", "Contraseña"),
                                placeholder = "••••••••",
                                password = true,
                                enabled = !busy,
                                onSubmit = connectAction,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(allowHttp, { allowHttp = it }, enabled = !busy)
                            Text(t("Trust plain HTTP for this server", "Confiar en HTTP sin cifrar para este servidor"), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        }
                        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                        if (statusMsg != null && errorMsg == null) Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)

                        DesktopConnectionActions(
                            primaryLabel = if (activeCalibre != null) t("Save connection", "Guardar conexión") else t("Connect to library", "Conectar a la biblioteca"),
                            enabled = url.isNotBlank(),
                            busy = busy,
                            onPrimary = connectAction,
                            onTestConnection = onTestCalibre?.let { test ->
                                {
                                    scope.launch {
                                        busy = true; statusMsg = null; errorMsg = null
                                        test(url, user, pass, allowHttp)
                                            .onSuccess { statusMsg = tr("Connection verified.", "Conexión verificada.") }
                                            .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                        busy = false
                                    }
                                }
                            },
                        )

                        if (calibreServers.isNotEmpty()) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                            DesktopSectionLabel(t("Saved servers", "Servidores guardados"), topPadding = 4.dp)
                            calibreServers.forEach { s ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.displayName, style = MaterialTheme.typography.bodyMedium, color = if (s.id == activeCalibre?.id) Ink.Accent else Ink.Text)
                                        Text(s.endpoint, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                    }
                                    if (s.id != activeCalibre?.id) TextButton(onClick = { onSelectCalibre(s.id) }) { Text(t("Use", "Usar")) }
                                    TextButton(onClick = { onRemoveCalibre(s.id) }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
                                }
                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                            }
                        }
                    }

                    "Shelfmark" -> {
                        var url by remember(shelfmarkConnection?.normalizedEndpoint) { mutableStateOf(shelfmarkConnection?.endpoint.orEmpty()) }
                        var name by remember(shelfmarkConnection?.normalizedEndpoint) { mutableStateOf(shelfmarkConnection?.name.orEmpty()) }
                        var apiKey by remember(shelfmarkConnection?.normalizedEndpoint) { mutableStateOf(shelfmarkConnection?.apiKey.orEmpty()) }
                        var allowHttp by remember(shelfmarkConnection?.normalizedEndpoint) { mutableStateOf(shelfmarkConnection?.allowHttp ?: false) }

                        val connectAction: () -> Unit = {
                            if (!busy && url.isNotBlank()) {
                                scope.launch {
                                    busy = true; statusMsg = null; errorMsg = null
                                    onSaveShelfmark(name, url, apiKey, allowHttp)
                                        .onSuccess { statusMsg = tr("Connected to Shelfmark.", "Conectado a Shelfmark.") }
                                        .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                    busy = false
                                }
                            }
                        }

                        DesktopSectionLabel(t("Shelfmark (Browse)", "Shelfmark (Explorar)"), topPadding = 4.dp)
                        DesktopEditorialFormField(
                            value = url,
                            onValueChange = { url = it },
                            label = t("Server URL", "URL del servidor"),
                            placeholder = "https://shelf.example.com",
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopEditorialFormField(
                            value = name,
                            onValueChange = { name = it },
                            label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                            placeholder = t("Home Shelfmark", "Shelfmark de casa"),
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopEditorialFormField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = t("API Key (optional for open LAN)", "Clave API (opcional en red local abierta)"),
                            placeholder = t("Paste SHELFMARK_API_KEY", "Pega SHELFMARK_API_KEY"),
                            password = true,
                            enabled = !busy,
                            onSubmit = connectAction,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(allowHttp, { allowHttp = it }, enabled = !busy)
                            Text(t("Trust plain HTTP for this server", "Confiar en HTTP sin cifrar para este servidor"), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        }
                        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                        if (statusMsg != null && errorMsg == null) Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)

                        DesktopConnectionActions(
                            primaryLabel = if (shelfmarkConnection != null) t("Save Shelfmark", "Guardar Shelfmark") else t("Connect Shelfmark", "Conectar Shelfmark"),
                            enabled = url.isNotBlank(),
                            busy = busy,
                            onPrimary = connectAction,
                            onTestConnection = onTestShelfmark?.let { test ->
                                {
                                    scope.launch {
                                        busy = true; statusMsg = null; errorMsg = null
                                        test(url, apiKey, allowHttp)
                                            .onSuccess { statusMsg = tr("Connection verified.", "Conexión verificada.") }
                                            .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                        busy = false
                                    }
                                }
                            },
                            secondaryDestructiveLabel = if (shelfmarkConnection != null) t("Disconnect", "Desconectar") else null,
                            onSecondaryDestructive = if (shelfmarkConnection != null) onClearShelfmark else null,
                        )
                    }

                    else -> {
                        var url by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.endpoint.orEmpty()) }
                        var name by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.name.orEmpty()) }
                        var authMode by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.authMode ?: SuwayomiAuthMode.NONE) }
                        var user by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.username.orEmpty()) }
                        var pass by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.password.orEmpty()) }
                        var token by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.bearerToken.orEmpty()) }
                        var allowHttp by remember(activeSuwayomi?.id) { mutableStateOf(activeSuwayomi?.allowHttp ?: false) }
                        val lang = LocalAppLanguage.current
                        val credentialsValid = when (authMode) {
                            SuwayomiAuthMode.NONE -> true
                            SuwayomiAuthMode.BASIC, SuwayomiAuthMode.SIMPLE_LOGIN, SuwayomiAuthMode.COOKIE_LOGIN ->
                                user.isNotBlank() && pass.isNotBlank()
                            SuwayomiAuthMode.BEARER -> token.isNotBlank()
                        }

                        val connectAction: () -> Unit = {
                            if (!busy && url.isNotBlank() && credentialsValid) {
                                scope.launch {
                                    busy = true; statusMsg = null; errorMsg = null
                                    onSaveSuwayomi(name, url, authMode, user, pass, token, allowHttp)
                                        .onSuccess { statusMsg = tr("Connected & synced Suwayomi.", "Conectado y sincronizado con Suwayomi.") }
                                        .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                    busy = false
                                }
                            }
                        }

                        DesktopSectionLabel("Suwayomi-Server", topPadding = 4.dp)
                        DesktopEditorialFormField(
                            value = url,
                            onValueChange = { url = it },
                            label = t("Server URL", "URL del servidor"),
                            placeholder = "https://manga.example.com",
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopEditorialFormField(
                            value = name,
                            onValueChange = { name = it },
                            label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                            placeholder = t("Home Suwayomi", "Suwayomi de casa"),
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t("Authentication", "Autenticación"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                            CleanSegmentedTray(
                                options = SuwayomiAuthMode.entries,
                                selected = authMode,
                                labelOf = { SharedLabels.suwayomiAuthLabel(it, lang).substringBefore(" (") },
                                onSelect = { authMode = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (authMode == SuwayomiAuthMode.BASIC || authMode == SuwayomiAuthMode.SIMPLE_LOGIN || authMode == SuwayomiAuthMode.COOKIE_LOGIN) {
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                DesktopEditorialFormField(
                                    value = user,
                                    onValueChange = { user = it },
                                    label = t("Username", "Usuario"),
                                    placeholder = "reader",
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                )
                                DesktopEditorialFormField(
                                    value = pass,
                                    onValueChange = { pass = it },
                                    label = t("Password", "Contraseña"),
                                    placeholder = "••••••••",
                                    password = true,
                                    enabled = !busy,
                                    onSubmit = connectAction,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else if (authMode == SuwayomiAuthMode.BEARER) {
                            DesktopEditorialFormField(
                                value = token,
                                onValueChange = { token = it },
                                label = t("Bearer access token", "Token de acceso Bearer"),
                                placeholder = t("Paste access token", "Pega el token de acceso"),
                                password = true,
                                enabled = !busy,
                                onSubmit = connectAction,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(allowHttp, { allowHttp = it }, enabled = !busy)
                            Text(t("Trust plain HTTP for this server", "Confiar en HTTP sin cifrar para este servidor"), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        }
                        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                        if (statusMsg != null && errorMsg == null) Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)

                        DesktopConnectionActions(
                            primaryLabel = if (activeSuwayomi != null) t("Save Suwayomi server", "Guardar servidor Suwayomi") else t("Connect Suwayomi", "Conectar Suwayomi"),
                            enabled = url.isNotBlank() && credentialsValid,
                            busy = busy,
                            onPrimary = connectAction,
                            onTestConnection = onTestSuwayomi?.let { test ->
                                {
                                    scope.launch {
                                        busy = true; statusMsg = null; errorMsg = null
                                        test(url, authMode, user, pass, token, allowHttp)
                                            .onSuccess { statusMsg = tr("Connection verified.", "Conexión verificada.") }
                                            .onFailure { errorMsg = it.message ?: tr("Connection failed.", "Error de conexión.") }
                                        busy = false
                                    }
                                }
                            },
                        )

                        if (suwayomiServers.isNotEmpty()) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                            DesktopSectionLabel(t("Saved servers", "Servidores guardados"), topPadding = 4.dp)
                            suwayomiServers.forEach { s ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.displayName, style = MaterialTheme.typography.bodyMedium, color = if (s.id == activeSuwayomi?.id) Ink.Accent else Ink.Text)
                                        Text("${s.endpoint} · ${s.authMode.localizedLabel()}", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                    }
                                    if (s.id != activeSuwayomi?.id) TextButton(onClick = { onSelectSuwayomi(s.id) }) { Text(t("Use", "Usar")) }
                                    TextButton(onClick = { onRemoveSuwayomi(s.id) }) { Text(t("Remove", "Eliminar"), color = Ink.Error) }
                                }
                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (DesktopPaths.isWindows) {
                            t(
                                "Credentials are encrypted with Windows DPAPI and isolated per origin.",
                                "Las credenciales se cifran con Windows DPAPI y se aíslan por origen.",
                            )
                        } else {
                            t(
                                "Credentials are encrypted locally with AES-256-GCM and isolated per origin.",
                                "Las credenciales se cifran localmente con AES-256-GCM y se aíslan por origen.",
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                    )
                }
            }
        }
    }
}
