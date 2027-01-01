package app.dandelion.reader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.OpenRouterConfigPanel
import app.dandelion.reader.ai.OpenRouterModel
import app.dandelion.reader.data.*
import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.i18n.*
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.ReaderSlimSlider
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

enum class DesktopSettingsCategory {
    READING,
    FILES_AND_SOURCES,
    DOWNLOADS,
    AI_ASSISTANT,
    APPEARANCE,
    UPDATES_AND_ABOUT,
}

private data class DesktopSettingsSearchHit(
    val category: DesktopSettingsCategory,
    val title: String,
    val section: String,
    val keywords: String,
)

/**
 * Editorial Folio Settings view (Proposal A) —
 * flat master-detail sub-rail + spacious detail column using typography, whitespace,
 * and quiet 0.5dp hairlines (zero boxed cards or pill badges).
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
    initialCategory: DesktopSettingsCategory? = null,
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
    val lang = LocalAppLanguage.current
    val folder = if (manga) paths.mangaDownloadDir else paths.booksDownloadDir

    val availableCategories = remember(manga) {
        if (manga) {
            listOf(
                DesktopSettingsCategory.READING,
                DesktopSettingsCategory.FILES_AND_SOURCES,
                DesktopSettingsCategory.DOWNLOADS,
                DesktopSettingsCategory.APPEARANCE,
                DesktopSettingsCategory.UPDATES_AND_ABOUT,
            )
        } else {
            listOf(
                DesktopSettingsCategory.READING,
                DesktopSettingsCategory.FILES_AND_SOURCES,
                DesktopSettingsCategory.DOWNLOADS,
                DesktopSettingsCategory.AI_ASSISTANT,
                DesktopSettingsCategory.APPEARANCE,
                DesktopSettingsCategory.UPDATES_AND_ABOUT,
            )
        }
    }

    val resolvedInitialCategory = remember(manga, initialCategory, initialShowOpenRouterDialog) {
        val candidate = when {
            initialCategory != null -> initialCategory
            initialShowOpenRouterDialog && !manga -> DesktopSettingsCategory.AI_ASSISTANT
            else -> DesktopSettingsCategory.READING
        }
        if (candidate in availableCategories) candidate else DesktopSettingsCategory.READING
    }

    var selectedCategory by remember(manga, resolvedInitialCategory) { mutableStateOf(resolvedInitialCategory) }
    var searchQuery by remember(manga) { mutableStateOf("") }
    val scroll = key(manga, selectedCategory, initialScrollPx) { rememberScrollState(initialScrollPx) }
    var showOpenRouterDialog by remember { mutableStateOf(initialShowOpenRouterDialog) }
    var confirmRemoveBookFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }

    val readingSummary = if (manga) {
        "${SharedLabels.mangaReaderMode(preferences.mangaReaderMode.name, lang)} · ${SharedLabels.mangaBackground(preferences.mangaReaderBackground.name, lang)}"
    } else {
        "${SharedLabels.readingMode(preferences.mode.name, lang)} · ${preferences.pageTheme.localizedLabel()}"
    }
    val sourcesSummary = if (manga) {
        buildList {
            if (mangaLocalFolders.isNotEmpty()) add(if (mangaLocalFolders.size == 1) t("1 folder", "1 carpeta") else t("${mangaLocalFolders.size} folders", "${mangaLocalFolders.size} carpetas"))
            if (preferences.mangaLocalMode) {
                add(if (localRepos.isEmpty()) t("Local mode", "Modo local") else t("Local · ${localRepos.size} repo${if (localRepos.size == 1) "" else "s"}", "Local · ${localRepos.size} repo${if (localRepos.size == 1) "" else "s"}"))
            } else {
                add(activeSuwayomi?.displayName ?: t("No server", "Sin servidor"))
            }
        }.joinToString(" · ")
    } else {
        buildList {
            if (bookLocalFolders.isNotEmpty()) add(if (bookLocalFolders.size == 1) t("1 folder", "1 carpeta") else t("${bookLocalFolders.size} folders", "${bookLocalFolders.size} carpetas"))
            activeCalibre?.displayName?.let(::add)
            if (isEmpty()) add(t("Local & servers", "Local y servidores"))
        }.joinToString(" · ")
    }
    val downloadsSummary = if (!manga && removableBooks.isNotEmpty()) {
        if (removableBooks.size == 1) t("1 cached book", "1 libro en caché")
        else t("${removableBooks.size} cached books", "${removableBooks.size} libros en caché")
    } else {
        folder.name
    }
    val aiSummary = if (openRouterConfig.isConfigured) {
        openRouterConfig.displayModel
    } else {
        t("Not configured", "Sin configurar")
    }
    val appearanceSummary = "${preferences.appTheme.localizedLabel()} · ${preferences.appLanguage.nativeLabel}"
    val updateSummary = when (updateState) {
        is AppUpdateState.UpdateAvailable -> t("v${updateState.release.version} available", "v${updateState.release.version} disponible")
        is AppUpdateState.Downloading -> t("Downloading…", "Descargando…")
        else -> "v${BuildConfig.VERSION_NAME}"
    }

    val searchCatalog = remember(manga, lang) {
        buildList {
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.READING, tr("Reading mode & page appearance", "Modo de lectura y apariencia", lang), tr("Reading", "Lectura", lang), "mode continuous paged paper double webtoon rtl ltr sepia dark night background"))
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.READING, tr("Brightness dimming", "Atenuación de brillo", lang), tr("Reading", "Lectura", lang), "brightness dimming dark screen night"))
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.READING, tr("Tap zones, crop margins & keep awake", "Zonas táctiles, márgenes y pantalla encendida", lang), tr("Reading", "Lectura", lang), "tap zones crop white margins double page wide rtl awake"))
            if (manga) {
                add(DesktopSettingsSearchHit(DesktopSettingsCategory.READING, tr("Incognito, notifications & preload pages", "Incógnito, notificaciones y precarga", lang), tr("Reading", "Lectura", lang), "incognito chapter notifications preload webtoon side padding"))
            }
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.FILES_AND_SOURCES, tr("Local files & watched folders", "Archivos y carpetas locales", lang), tr("Files & sources", "Archivos y fuentes", lang), "local folder import pdf epub cbz cbr comic rescan"))
            add(
                DesktopSettingsSearchHit(
                    DesktopSettingsCategory.FILES_AND_SOURCES,
                    if (manga) tr("Local mode, extension repos & shelves", "Modo local, repositorios y estanterías", lang) else tr("Calibre-Web, Shelfmark & format filter", "Calibre-Web, Shelfmark y formatos", lang),
                    tr("Files & sources", "Archivos y fuentes", lang),
                    if (manga) "suwayomi server local mode mihon tachiyomi extension repo shelf category queue pull refresh sync update" else "calibre opds shelfmark server pdf epub only",
                ),
            )
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.DOWNLOADS, tr("Downloads folder & offline cleanup", "Carpeta de descargas y limpieza", lang), tr("Downloads", "Descargas", lang), "downloads folder open remove delete clear storage cache"))
            if (!manga) {
                add(DesktopSettingsSearchHit(DesktopSettingsCategory.AI_ASSISTANT, tr("OpenRouter AI Assistant & model", "Asistente IA OpenRouter y modelo", lang), tr("AI Assistant", "Asistente IA", lang), "ai assistant openrouter api key model claude gemini gpt python web search"))
            }
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.APPEARANCE, tr("App theme & language", "Tema de la aplicación e idioma", lang), tr("Appearance & HUD", "Apariencia y HUD", lang), "theme green purple oled dark ocean light language english español"))
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.APPEARANCE, tr("Progress bar, Mini-HUD & left column", "Barra de progreso, Mini-HUD y columna izquierda", lang), tr("Appearance & HUD", "Apariencia y HUD", lang), "progress bar position mini hud sidebar left column width customize"))
            add(DesktopSettingsSearchHit(DesktopSettingsCategory.UPDATES_AND_ABOUT, tr("Check for updates & version info", "Buscar actualizaciones y versión", lang), tr("Updates & about", "Actualizaciones", lang), "update release github version about dandelion"))
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
        Column(modifier = Modifier.fillMaxSize().background(Ink.Background)) {
            DesktopWorkspaceHeader(
                title = if (manga) t("Manga settings", "Ajustes de manga") else t("Book settings", "Ajustes de libros"),
                trailingContent = {
                    DesktopEditorialSearchField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = t("Search settings…", "Buscar ajustes…"),
                        modifier = Modifier.width(220.dp),
                    )
                },
            )
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Left Editorial Folio Sub-Rail (flat, hairline-separated, zero pills/cards)
                Column(
                    modifier = Modifier
                        .width(244.dp)
                        .fillMaxHeight()
                        .padding(vertical = 14.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        availableCategories.forEach { cat ->
                            val (label, subtitle, icon, accentSub) = when (cat) {
                                DesktopSettingsCategory.READING -> Quad(
                                    t("Reading", "Lectura"),
                                    readingSummary,
                                    if (manga) Symbols.Manga else Symbols.Book,
                                    false,
                                )
                                DesktopSettingsCategory.FILES_AND_SOURCES -> Quad(
                                    t("Files & sources", "Archivos y fuentes"),
                                    sourcesSummary,
                                    Symbols.Folder,
                                    false,
                                )
                                DesktopSettingsCategory.DOWNLOADS -> Quad(
                                    t("Downloads", "Descargas"),
                                    downloadsSummary,
                                    Symbols.Download,
                                    false,
                                )
                                DesktopSettingsCategory.AI_ASSISTANT -> Quad(
                                    t("AI Assistant", "Asistente IA"),
                                    aiSummary,
                                    Symbols.Sparkle,
                                    openRouterConfig.isConfigured,
                                )
                                DesktopSettingsCategory.APPEARANCE -> Quad(
                                    t("Appearance & HUD", "Apariencia y HUD"),
                                    appearanceSummary,
                                    Symbols.Contrast,
                                    false,
                                )
                                DesktopSettingsCategory.UPDATES_AND_ABOUT -> Quad(
                                    t("Updates & about", "Actualizaciones"),
                                    updateSummary,
                                    Symbols.CloudUpdate,
                                    updateState is AppUpdateState.UpdateAvailable,
                                )
                            }
                            DesktopSettingsRailItem(
                                label = label,
                                subtitle = subtitle,
                                icon = icon,
                                selected = searchQuery.isBlank() && selectedCategory == cat,
                                accentSubtitle = accentSub,
                                onClick = {
                                    searchQuery = ""
                                    selectedCategory = cat
                                },
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        color = Ink.Line.copy(alpha = 0.45f),
                        thickness = 0.5.dp,
                    )
                    DesktopSettingsRailItem(
                        label = t("Reading history", "Historial de lectura"),
                        subtitle = t("Stats, streak & sessions", "Estadísticas y sesiones"),
                        icon = Symbols.History,
                        selected = false,
                        accentSubtitle = false,
                        onClick = onOpenHistory,
                    )
                }

                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)

                // Right Focused Detail Column (flat on Ink.Background, generous editorial spacing)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(scroll),
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 700.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 36.dp, vertical = 26.dp),
                    ) {
                        val trimmedQuery = searchQuery.trim()
                        if (trimmedQuery.isNotEmpty()) {
                            val needle = normalizeSearch(trimmedQuery)
                            val hits = searchCatalog.filter { hit ->
                                normalizeSearch("${hit.title} ${hit.section} ${hit.keywords}").contains(needle)
                            }
                            Text(
                                t("Search results", "Resultados"),
                                style = MaterialTheme.typography.headlineMedium,
                                color = Ink.Text,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (hits.isEmpty()) t("No settings matching \"$trimmedQuery\"", "No hay ajustes que coincidan con «$trimmedQuery»")
                                else if (hits.size == 1) t("1 matching group", "1 grupo coincidente")
                                else t("${hits.size} matching groups", "${hits.size} grupos coincidentes"),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.Muted,
                            )
                            HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                            hits.forEachIndexed { idx, hit ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            selectedCategory = hit.category
                                            searchQuery = ""
                                        }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(hit.title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                                        Spacer(Modifier.height(2.dp))
                                        Text(hit.section, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)
                                    }
                                    Icon(Symbols.Forward, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
                                }
                                if (idx < hits.lastIndex) {
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                                }
                            }
                        } else when (selectedCategory) {
                            DesktopSettingsCategory.READING -> {
                                DesktopSettingsPaneHeader(
                                    title = t("Reading", "Lectura"),
                                    subtitle = if (manga) {
                                        t("Default manga canvas, pacing, and chapter comfort.", "Lienzo predeterminado de manga, ritmo y comodidad.")
                                    } else {
                                        t("Default book layout, page tones, and reading comfort.", "Diseño predeterminado de libros, tonos de página y comodidad.")
                                    },
                                )
                                if (manga) {
                                    MangaReadingSettings(preferences, onUpdatePreferences)
                                } else {
                                    DesktopBookReadingPreview(
                                        mode = preferences.mode,
                                        pageTheme = preferences.pageTheme,
                                        dimming = preferences.pdfDimming,
                                        rtlSpreads = preferences.pdfDoublePageRtl,
                                        miniHud = preferences.readerMiniHud,
                                    )
                                    Spacer(Modifier.height(20.dp))
                                    DesktopSettingsEyebrow(t("Default reading mode", "Modo de lectura predeterminado"))
                                    Spacer(Modifier.height(8.dp))
                                    DesktopModePicker(preferences.mode) { m -> onUpdatePreferences { it.copy(mode = m) } }

                                    Spacer(Modifier.height(20.dp))
                                    DesktopSettingsEyebrow(t("Page appearance", "Apariencia de la página"))
                                    Spacer(Modifier.height(8.dp))
                                    DesktopPageThemePicker(preferences.pageTheme) { pt -> onUpdatePreferences { it.copy(pageTheme = pt) } }

                                    Spacer(Modifier.height(20.dp))
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(t("Brightness dimming", "Atenuación de brillo"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                                        if (preferences.pdfDimming > 0.005f) {
                                            Text(
                                                t("Reset", "Restablecer"),
                                                color = Ink.Muted,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { onUpdatePreferences { it.copy(pdfDimming = 0f) } }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text("${(preferences.pdfDimming * 100).roundToInt()}%", color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    ReaderSlimSlider(
                                        value = preferences.pdfDimming,
                                        valueRange = 0f..0.7f,
                                        onValueChange = { v -> onUpdatePreferences { it.copy(pdfDimming = v) } },
                                    )

                                    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                    DesktopSettingsEyebrow(t("Behavior & comfort", "Comportamiento y comodidad"))
                                    Spacer(Modifier.height(6.dp))
                                    BookReadingSettings(preferences, onUpdatePreferences)
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
                                    DesktopSettingsSwitchRow(
                                        t("Keep screen awake", "Mantener la pantalla encendida"),
                                        t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"),
                                        preferences.keepAwake,
                                    ) { v -> onUpdatePreferences { it.copy(keepAwake = v) } }
                                }
                            }

                            DesktopSettingsCategory.FILES_AND_SOURCES -> {
                                DesktopSettingsPaneHeader(
                                    title = t("Files & sources", "Archivos y fuentes"),
                                    subtitle = if (manga) {
                                        t("Watched local comic folders, Mihon extensions, Suwayomi servers, and shelves.", "Carpetas locales de cómics, extensiones Mihon, servidores Suwayomi y estanterías.")
                                    } else {
                                        t("Watched local folders, direct file imports, Calibre-Web, and Shelfmark.", "Carpetas locales supervisadas, importaciones directas, Calibre-Web y Shelfmark.")
                                    },
                                )
                                if (manga) {
                                    MangaLocalFilesSettings(
                                        comicLocalFolders = mangaLocalFolders,
                                        onImportLocalComic = onImportLocalComic,
                                        onAddComicFolder = onAddComicFolder,
                                        onRemoveComicFolder = onRemoveComicFolder,
                                        onRescanComicFolders = onRescanComicFolders,
                                    )
                                    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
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
                                    DesktopSettingsEyebrow(t("Local files & folders", "Archivos y carpetas locales"))
                                    Spacer(Modifier.height(6.dp))
                                    if (bookLocalFolders.isEmpty()) {
                                        Text(
                                            t(
                                                "Import individual PDF or EPUB files, or add a folder to scan subfolders automatically when refreshing.",
                                                "Importa archivos PDF o EPUB individuales, o añade una carpeta para escanear subcarpetas automáticamente al actualizar.",
                                            ),
                                            color = Ink.Muted,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                    } else {
                                        bookLocalFolders.forEachIndexed { idx, f ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(Symbols.Folder, null, tint = Ink.Accent, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(12.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(f.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    val sub = f.lastError ?: listOf(
                                                        LocalFolderSupport.formatBookCount(f.bookCount, lang),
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
                                            if (idx < bookLocalFolders.lastIndex) {
                                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
                                            }
                                        }
                                        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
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
                                            t("Also runs when clicking Refresh in Library", "También se ejecuta al pulsar Actualizar en la Biblioteca"),
                                            onClick = onRescanBookFolders,
                                        )
                                    }

                                    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                    DesktopSettingsEyebrow(t("Library & sources", "Biblioteca y fuentes"))
                                    Spacer(Modifier.height(6.dp))
                                    DesktopConnectionStatusRow(
                                        title = t("Manage Calibre servers", "Gestionar servidores Calibre"),
                                        subtitle = activeCalibre?.let { "${it.displayName} · ${it.endpoint}" } ?: t("Not connected", "Sin conectar"),
                                        connected = activeCalibre != null,
                                        icon = Symbols.Server,
                                        onClick = onOpenServers,
                                    )
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
                                    DesktopConnectionStatusRow(
                                        title = t("Configure Shelfmark", "Configurar Shelfmark"),
                                        subtitle = shelfmarkConnection?.let { "${it.displayName} · ${it.normalizedEndpoint}" } ?: t("Not connected", "Sin conectar"),
                                        connected = shelfmarkConnection != null,
                                        icon = Symbols.Browse,
                                        onClick = onOpenShelfmark,
                                    )
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
                                    DesktopSettingsSwitchRow(
                                        t("PDF & EPUB only", "Solo PDF y EPUB"),
                                        t("Hide formats that cannot be opened here", "Oculta formatos que no se pueden abrir aquí"),
                                        preferences.bookHideNonPdf,
                                    ) { v -> onUpdatePreferences { it.copy(bookHideNonPdf = v) } }
                                }
                            }

                            DesktopSettingsCategory.DOWNLOADS -> {
                                DesktopSettingsPaneHeader(
                                    title = t("Downloads", "Descargas"),
                                    subtitle = t("Offline storage location and cached file cleanup.", "Ubicación de almacenamiento sin conexión y limpieza de archivos en caché."),
                                )
                                DesktopSettingsEyebrow(t("Storage folder", "Carpeta de almacenamiento"))
                                Spacer(Modifier.height(8.dp))
                                Text(folder.absolutePath, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.height(8.dp))
                                DesktopActionRow(t("Open downloads folder", "Abrir carpeta de descargas"), Symbols.Export) {
                                    WindowsPlatform.openInFileManager(folder)
                                }

                                val hasCleanup = (!manga && removableBooks.isNotEmpty()) || (manga && mangaRepo != null && (preferences.mangaLocalMode || activeSuwayomi != null))
                                if (hasCleanup) {
                                    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                    DesktopSettingsEyebrow(t("Storage cleanup", "Limpieza de almacenamiento"))
                                    Spacer(Modifier.height(6.dp))
                                    if (!manga && removableBooks.isNotEmpty()) {
                                        ConfirmDownloadRemoval(
                                            t("Remove downloaded PDFs", "Eliminar PDF descargados"),
                                            t("Keep imported PDFs and reading progress.", "Se conservarán los PDF importados y el progreso de lectura."),
                                        ) { onRemoveBooks(removableBooks) }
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
                                                    t(
                                                        "Remove chapters from $host on this computer? Server copies will be kept.",
                                                        "¿Eliminar de este ordenador los capítulos de $host? Se conservarán las copias del servidor.",
                                                    ),
                                                ) { mangaRepo.removeLocalDownloads(activeSuwayomi.id) }
                                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.32f), thickness = 0.5.dp)
                                                ConfirmDownloadRemoval(
                                                    t("Remove downloads on Suwayomi", "Eliminar descargas de Suwayomi"),
                                                    t(
                                                        "Delete every downloaded chapter on $host for all users? This cannot be undone. Local copies will be kept.",
                                                        "¿Eliminar todos los capítulos descargados en $host para todos los usuarios? No se puede deshacer. Se conservarán las copias locales.",
                                                    ),
                                                ) { mangaRepo.removeServerDownloads(activeSuwayomi.id) }
                                            }
                                        }
                                    }
                                }
                            }

                            DesktopSettingsCategory.AI_ASSISTANT -> {
                                DesktopSettingsPaneHeader(
                                    title = t("AI Assistant", "Asistente IA"),
                                    subtitle = t("Explain passages, attach native PDF pages, run Python, and search the web via OpenRouter.", "Explica pasajes, adjunta páginas PDF nativas, ejecuta Python y busca en la web con OpenRouter."),
                                )
                                DesktopSettingsEyebrow(t("OpenRouter provider", "Proveedor OpenRouter"))
                                Spacer(Modifier.height(10.dp))
                                if (openRouterConfig.isConfigured) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(Modifier.size(7.dp).clip(CircleShape).background(Ink.Accent))
                                        Text(openRouterConfig.displayModel, color = Ink.Text, style = MaterialTheme.typography.titleMedium)
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "${openRouterConfig.modelSlug} · ${if (DesktopPaths.isWindows) t("Encrypted with Windows DPAPI", "Cifrado con Windows DPAPI") else t("Encrypted with AES-256-GCM", "Cifrado con AES-256-GCM")}",
                                        color = Ink.Muted,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    DesktopActionRow(
                                        t("Edit OpenRouter model & key", "Editar modelo y clave de OpenRouter"),
                                        Symbols.Sparkle,
                                        onClick = { showOpenRouterDialog = true },
                                    )
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(Modifier.size(7.dp).clip(CircleShape).background(Ink.Muted.copy(alpha = 0.5f)))
                                        Text(t("Not configured", "Sin configurar"), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    DesktopActionRow(
                                        t("Configure OpenRouter", "Configurar OpenRouter"),
                                        Symbols.Sparkle,
                                        t("Add your API key and choose a file-capable model", "Añade tu clave API y elige un modelo compatible con archivos"),
                                        onClick = { showOpenRouterDialog = true },
                                    )
                                }
                            }

                            DesktopSettingsCategory.APPEARANCE -> {
                                DesktopSettingsPaneHeader(
                                    title = t("Appearance & HUD", "Apariencia y HUD"),
                                    subtitle = t("Global theme, language, reader overlays, and desktop navigation layout.", "Tema global, idioma, indicadores del lector y diseño de navegación."),
                                )
                                DesktopSettingsEyebrow(t("App theme", "Tema de la aplicación"))
                                Spacer(Modifier.height(10.dp))
                                DesktopAppThemePicker(preferences.appTheme) { theme -> onUpdatePreferences { it.copy(appTheme = theme) } }

                                Spacer(Modifier.height(20.dp))
                                DesktopSettingsEyebrow(t("Language", "Idioma"))
                                Spacer(Modifier.height(10.dp))
                                CleanSegmentedTray(
                                    options = AppLanguage.entries,
                                    selected = preferences.appLanguage,
                                    labelOf = { it.nativeLabel },
                                    onSelect = { selectedLang -> onUpdatePreferences { it.copy(appLanguage = selectedLang) } },
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                HorizontalDivider(Modifier.padding(vertical = 20.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                DesktopSettingsEyebrow(t("Reader chrome", "Interfaz del lector"))
                                Spacer(Modifier.height(10.dp))
                                Text(t("Reading progress bar position", "Posición de la barra de progreso"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(8.dp))
                                app.dandelion.reader.reader.ReaderProgressBarPositionPicker(
                                    selected = preferences.readerProgressBarPosition,
                                    onSelect = { pos -> onUpdatePreferences { it.copy(readerProgressBarPosition = pos) } },
                                )
                                Spacer(Modifier.height(10.dp))
                                DesktopSettingsSwitchRow(
                                    t("Always-on mini-HUD", "Mini-HUD siempre visible"),
                                    t("Show subtle page, clock, and battery strip while reading", "Muestra una discreta barra con la página, el reloj y la batería al leer"),
                                    preferences.readerMiniHud,
                                ) { v -> onUpdatePreferences { it.copy(readerMiniHud = v) } }

                                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                                DesktopSettingsEyebrow(t("Workspace navigation", "Navegación del espacio de trabajo"))
                                Spacer(Modifier.height(6.dp))
                                val sidebarSummary = if (preferences.sidebarCollapsed) {
                                    t("Icon Rail (68dp)", "Barra de iconos (68dp)")
                                } else if (preferences.leftSidebarWidthDp != null) {
                                    t("Custom (${preferences.effectiveLeftSidebarWidthDp}dp)", "Personalizado (${preferences.effectiveLeftSidebarWidthDp}dp)")
                                } else {
                                    "${SharedLabels.desktopSidebarWidth(preferences.sidebarWidthPreset.name, lang)} (${preferences.sidebarWidthPreset.widthDp}dp)"
                                }
                                DesktopActionRow(t("Customize left column", "Personalizar columna izquierda"), Symbols.Edit, sidebarSummary, onClick = onOpenLeftColumnCustomizer)
                            }

                            DesktopSettingsCategory.UPDATES_AND_ABOUT -> {
                                DesktopSettingsPaneHeader(
                                    title = t("Updates & about", "Actualizaciones y acerca de"),
                                    subtitle = t("Release checks and installation details for this desktop build.", "Comprobación de versiones y detalles de esta compilación de escritorio."),
                                )
                                DesktopCheckForUpdatesRow(
                                    state = updateState,
                                    currentVersion = BuildConfig.VERSION_NAME,
                                    onCheck = onCheckForUpdates,
                                    onInstall = onInstallUpdate,
                                )
                                HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                                DesktopSettingsEyebrow(t("About", "Acerca de"))
                                Spacer(Modifier.height(8.dp))
                                val platformLabel = when {
                                    DesktopPaths.isWindows -> t("Windows Desktop", "Escritorio de Windows")
                                    DesktopPaths.isMac -> t("macOS Desktop", "Escritorio de macOS")
                                    else -> t("Linux Desktop", "Escritorio de Linux")
                                }
                                Text("Dandelion Reader", style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    t("Version ${BuildConfig.VERSION_NAME} · $platformLabel", "Versión ${BuildConfig.VERSION_NAME} · $platformLabel"),
                                    color = Ink.Muted,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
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
        confirmRemoveBookFolder?.let { targetFolder ->
            AlertDialog(
                onDismissRequest = { confirmRemoveBookFolder = null },
                containerColor = Ink.Surface,
                title = { Text(t("Remove local folder?", "¿Quitar carpeta local?")) },
                text = {
                    Text(
                        t(
                            "Stops scanning \"${targetFolder.displayName}\" on refresh and removes its books from Dandelion Reader. Your original files on disk are never deleted and reading progress is kept.",
                            "Deja de escanear \"${targetFolder.displayName}\" al actualizar y quita sus libros de Dandelion Reader. Tus archivos originales nunca se eliminan y tu progreso de lectura se conserva.",
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRemoveBookFolder = null
                        onRemoveBookFolder(targetFolder.id)
                    }) { Text(t("Remove", "Quitar"), color = Ink.Error) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRemoveBookFolder = null }) { Text(t("Cancel", "Cancelar")) }
                },
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
internal fun DesktopSettingsEyebrow(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.85.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink.Muted.copy(alpha = 0.82f),
        modifier = modifier,
    )
}

@Composable
private fun DesktopSettingsPaneHeader(title: String, subtitle: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
    Spacer(Modifier.height(4.dp))
    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 20.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
}

@Composable
private fun DesktopSettingsRailItem(
    label: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    accentSubtitle: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val bg = when {
        selected -> Ink.Surface.copy(alpha = 0.82f)
        hovered -> Ink.Surface.copy(alpha = 0.40f)
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hoverable(interactionSource)
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(2.5.dp)
                .height(26.dp)
                .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp))
                .background(if (selected) Ink.Accent else Color.Transparent),
        )
        Spacer(Modifier.width(14.dp))
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) Ink.Accent else Ink.Muted,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) Ink.Text else Ink.Text.copy(alpha = 0.86f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (accentSubtitle) Ink.Accent else Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DesktopEditorialSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val ruleColor by animateColorAsState(
        targetValue = if (focused) Ink.Accent else Ink.Line.copy(alpha = 0.7f),
        animationSpec = tween(140),
        label = "settingsSearchRule",
    )
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Symbols.Search, null, tint = if (focused) Ink.Accent else Ink.Muted, modifier = Modifier.size(15.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = Ink.Text),
                    cursorBrush = SolidColor(Ink.Accent),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
                )
            }
            if (value.isNotEmpty()) {
                Icon(
                    Symbols.Close,
                    contentDescription = t("Clear search", "Limpiar búsqueda"),
                    tint = Ink.Muted,
                    modifier = Modifier
                        .size(14.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onValueChange("") },
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(if (focused) 1.2.dp else 0.75.dp).background(ruleColor))
    }
}

@Composable
internal fun DesktopConnectionStatusRow(
    title: String,
    subtitle: String,
    connected: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (connected) Ink.Accent else Ink.Muted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (connected) Ink.Accent else Ink.Muted.copy(alpha = 0.45f)),
                )
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Symbols.Forward, null, tint = Ink.Muted, modifier = Modifier.size(15.dp))
    }
}

@Composable
internal fun DesktopBookReadingPreview(
    mode: ReadingMode,
    pageTheme: PageTheme,
    dimming: Float,
    rtlSpreads: Boolean,
    miniHud: Boolean,
) {
    val (frameBg, pageBg, inkColor) = when (pageTheme) {
        PageTheme.ORIGINAL -> Triple(Color(0xFF1A1E20), Color(0xFFF3F3EE), Color(0xFF282C2A))
        PageTheme.SEPIA -> Triple(Color(0xFF241F17), Color(0xFFEBD9B7), Color(0xFF453621))
        PageTheme.DARK -> Triple(Color(0xFF101314), Color(0xFF1C2224), Color(0xFFCBD3D0))
        PageTheme.NIGHT -> Triple(Color(0xFF050506), Color(0xFF0A0B0C), Color(0xFFD7C79E))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(106.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(frameBg)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when (mode) {
            ReadingMode.DOUBLE_PAGE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    PreviewBookLeaf(pageBg, inkColor, if (rtlSpreads) "p. 115" else "Ch. IV", 84.dp, 74.dp)
                    PreviewBookLeaf(pageBg, inkColor, if (rtlSpreads) "Ch. IV" else "p. 115", 84.dp, 74.dp)
                }
            }
            ReadingMode.CONTINUOUS -> {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    PreviewBookLeaf(pageBg, inkColor, "The Quiet Atlas", 104.dp, 54.dp)
                    Box(Modifier.width(104.dp).height(20.dp).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)).background(pageBg))
                }
            }
            ReadingMode.PAPER -> {
                Box(
                    modifier = Modifier
                        .width(96.dp)
                        .height(78.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(pageBg)
                        .padding(6.dp),
                ) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.fillMaxWidth().height(3.dp).background(inkColor.copy(alpha = 0.72f)))
                            repeat(5) { Box(Modifier.fillMaxWidth(0.9f).height(2.dp).background(inkColor.copy(alpha = 0.35f))) }
                        }
                        Box(Modifier.width(0.5.dp).fillMaxHeight().background(Ink.Accent.copy(alpha = 0.55f)))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            repeat(6) { Box(Modifier.fillMaxWidth(0.85f).height(2.dp).background(inkColor.copy(alpha = 0.35f))) }
                        }
                    }
                    Box(Modifier.align(Alignment.Center).fillMaxWidth().height(0.5.dp).background(Ink.Accent.copy(alpha = 0.55f)))
                }
            }
            ReadingMode.BOOK -> {
                PreviewBookLeaf(pageBg, inkColor, "The Quiet Atlas", 92.dp, 76.dp)
            }
        }
        if (dimming > 0.005f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming.coerceIn(0f, 0.75f))))
        }
        if (miniHud) {
            Text(
                text = "114 / 320 · 36% · 22:40",
                fontSize = 9.5.sp,
                color = Color(0xCCECEEE8),
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PreviewBookLeaf(
    pageBg: Color,
    inkColor: Color,
    heading: String,
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp,
) {
    Column(
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(3.dp))
            .background(pageBg)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(heading, fontFamily = FontFamily.Serif, fontSize = 8.sp, lineHeight = 10.sp, color = inkColor, maxLines = 1)
        Box(Modifier.fillMaxWidth(0.92f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.84f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.88f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.64f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
    }
}

@Composable
internal fun DesktopMangaReadingPreview(
    mode: MangaReaderMode,
    background: MangaBackground,
    dimming: Float,
    rtlSpreads: Boolean,
    webtoonSidePadding: Int,
    miniHud: Boolean,
) {
    val palette = LocalAppPalette.current
    val canvasBg = mangaBackgroundColor(background, palette)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(106.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(canvasBg)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when (mode) {
            MangaReaderMode.WEBTOON -> {
                val stripWidth = (128f - (webtoonSidePadding.coerceIn(0, 360) / 360f) * 56f).dp
                Column(
                    modifier = Modifier.width(stripWidth).fillMaxHeight().background(Color(0xFFF1F2EE)).padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFFD7DCD9)).border(1.dp, Color(0xFF1E2224)))
                    Box(Modifier.fillMaxWidth().weight(1.3f).background(Color(0xFFC9D0CD)).border(1.dp, Color(0xFF1E2224)))
                }
            }
            MangaReaderMode.DOUBLE_PAGE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PreviewMangaLeaf(if (rtlSpreads) "2" else "1")
                    PreviewMangaLeaf(if (rtlSpreads) "1" else "2")
                }
            }
            MangaReaderMode.PAGED_RTL -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("←", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    PreviewMangaLeaf("RTL")
                }
            }
            MangaReaderMode.PAGED_LTR -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PreviewMangaLeaf("LTR")
                    Text("→", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (dimming > 0.005f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming.coerceIn(0f, 0.75f))))
        }
        if (miniHud) {
            Text(
                text = "Ch. 142 · 11 / 24 · 22:40",
                fontSize = 9.5.sp,
                color = Color(0xCCECEEE8),
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PreviewMangaLeaf(badge: String) {
    Column(
        modifier = Modifier
            .width(68.dp)
            .height(78.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFFF3F3F0))
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFFD9DFDD))
                .border(1.dp, Color(0xFF1D2022)),
            contentAlignment = Alignment.Center,
        ) {
            Text(badge, fontSize = 8.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF2B3133))
        }
        Row(Modifier.fillMaxWidth().weight(1.1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFC8D0CD)).border(1.dp, Color(0xFF1D2022)))
            Box(Modifier.weight(0.75f).fillMaxHeight().background(Color(0xFFDCE1DF)).border(1.dp, Color(0xFF1D2022)))
        }
    }
}

@Composable
internal fun DesktopSlimSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val thumbOffset by animateDpAsState(targetValue = if (checked) 16.dp else 2.dp)
    Box(
        modifier = Modifier
            .width(36.dp)
            .height(20.dp)
            .clip(CircleShape)
            .background(if (checked) Ink.Accent else Ink.Raised)
            .border(
                width = 0.6.dp,
                color = if (checked) Ink.Accent else Ink.Line,
                shape = CircleShape,
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(if (checked) Ink.OnAccent else Ink.Muted.copy(alpha = 0.85f)),
        )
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
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        PageTheme.entries.forEachIndexed { idx, theme ->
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
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(15.dp).clip(CircleShape).background(fill).border(1.2.dp, ring, CircleShape))
                    Spacer(Modifier.height(5.dp))
                    Text(
                        theme.localizedLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Ink.Accent else Ink.Muted,
                    )
                }
            }
            if (idx < PageTheme.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
private fun DesktopAppThemePicker(selected: AppTheme, onSelect: (AppTheme) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        AppTheme.entries.forEachIndexed { idx, theme ->
            val active = theme == selected
            val p = paletteFor(theme)
            val ring = if (active) Ink.Accent else p.line
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelect(theme) }
                    .padding(vertical = 10.dp, horizontal = 4.dp),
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
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Ink.Accent else Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (idx < AppTheme.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
internal fun DesktopSettingsSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { onChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        }
        DesktopSlimSwitch(checked = checked, onCheckedChange = onChange)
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
