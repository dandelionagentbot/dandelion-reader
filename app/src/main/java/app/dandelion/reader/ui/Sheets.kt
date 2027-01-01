package app.dandelion.reader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.OpenRouterConfigPanel
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.formatLocalizedRelativeDate
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.AppUpdateState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun sheetScrollGuard(): NestedScrollConnection = object : NestedScrollConnection {
    private var sheetDraggedDown = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y < 0f && source == NestedScrollSource.UserInput) {
            sheetDraggedDown = false
        }
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = when {
        // Sheet is already expanded (skipPartiallyExpanded = true): absorb leftover scroll-down
        // (finger-up) delta at the bottom edge so it never leaks into ModalBottomSheet.
        available.y < 0f -> {
            sheetDraggedDown = false
            Offset(0f, available.y)
        }
        // Absorb fling-driven overscroll at the top edge so flinging back up does not drag the sheet.
        source == NestedScrollSource.SideEffect && available.y > 0f -> Offset(0f, available.y)
        // User is actively pulling the sheet downward at the top edge: record so onPostFling lets it dismiss cleanly.
        source == NestedScrollSource.UserInput && available.y > 0f -> {
            sheetDraggedDown = true
            Offset.Zero
        }
        else -> Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val draggedSheet = sheetDraggedDown
        sheetDraggedDown = false
        return when {
            // Consume leftover upward fling velocity at the bottom of scrollable sheets so Material 3's
            // ModalBottomSheet does not pass it to sheetState.settle() and spring-bounce the sheet.
            available.y < 0f -> Velocity(0f, available.y)
            // If the user actually dragged the sheet downward, always pass downward velocity through to dismiss.
            draggedSheet && available.y > 0f -> Velocity.Zero
            // Otherwise, if inner content consumed downward velocity during a fling back to top, absorb the remainder.
            available.y > 0f && consumed.y > 0f -> Velocity(0f, available.y)
            else -> Velocity.Zero
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSheet(
    dismiss: () -> Unit,
    fixedHeight: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val maxHeight = with(density) { (LocalWindowInfo.current.containerSize.height * .84f).toDp() }
    val scrollGuard = remember { sheetScrollGuard() }
    val positionalThreshold = remember(density) { { with(density) { 32.dp.toPx() } } }
    val velocityThreshold = remember(density) { { with(density) { 75.dp.toPx() } } }
    val sheetState = rememberSaveable(
        density,
        saver = SheetState.Saver(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            confirmValueChange = { true },
            skipHiddenState = false,
        ),
    ) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            initialValue = SheetValue.Hidden,
            confirmValueChange = { true },
            skipHiddenState = false,
        )
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState,
        containerColor = Ink.Surface, contentColor = Ink.Text, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Ink.Muted.copy(alpha = .5f)) }) {
        val heightMod = if (fixedHeight) Modifier.height(maxHeight) else Modifier.heightIn(max = maxHeight)
        Column(Modifier.fillMaxWidth().then(heightMod).nestedScroll(scrollGuard).navigationBarsPadding(), content = content)
    }
}

@Composable
fun BookDetailSheet(
    item: LibraryBook,
    vm: LibraryViewModel,
    shelves: List<BookShelfEntity> = emptyList(),
    folderSource: String? = null,
    onSharePdf: (LibraryBook) -> Unit = { vm.sharePdf(it) },
    onExportPdf: (LibraryBook) -> Unit = { vm.exportPdfToDownloads(it) },
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    var confirmRemoveLocal by remember { mutableStateOf(false) }
    var editingLocal by remember { mutableStateOf(false) }
    ReaderSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCover(item.book, context, Modifier.width(88.dp).height(132.dp))
                Column(Modifier.weight(1f).padding(start = 20.dp)) {
                    Text(item.book.title, style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(8.dp))
                    val primaryAuthor = item.book.authors.firstOrNull()?.takeIf { it.isNotBlank() }
                    val localLabel = if (item.format == BookFormat.EPUB) t("Local EPUB", "EPUB local") else t("Local PDF", "PDF local")
                    Text(
                        item.book.author.ifBlank { if (item.book.isLocal) localLabel else "" },
                        color = if (primaryAuthor != null) Ink.Accent else Ink.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = if (primaryAuthor != null) {
                            Modifier.clickable { vm.setAuthorFilter(primaryAuthor); dismiss() }
                        } else Modifier,
                    )
                    if (item.book.series.isNotBlank()) {
                        Text(
                            item.book.series,
                            Modifier
                                .padding(top = 8.dp)
                                .clickable { vm.setSeriesFilter(item.book.series); dismiss() },
                            color = Ink.Warm,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val pubYear = LocalBookMetadataExtractor.formatPublicationYear(item.book.publishedAt, item.book.seenAt)
                    val metaBits = buildList {
                        if (item.book.publisher.isNotBlank()) add(item.book.publisher)
                        if (pubYear != null && !item.book.publisher.contains(pubYear)) add(pubYear)
                        if (item.book.language.isNotBlank()) add(item.book.language.uppercase(Locale.ROOT))
                        if (item.book.isbn.isNotBlank()) add("ISBN ${item.book.isbn}")
                    }
                    if (metaBits.isNotEmpty()) {
                        Text(
                            metaBits.joinToString(" · "),
                            Modifier.padding(top = 6.dp),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!folderSource.isNullOrBlank()) {
                        Row(
                            Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Symbols.Folder, null, Modifier.size(13.dp), tint = Ink.Muted)
                            Text(
                                folderSource,
                                color = Ink.Muted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (item.book.formats.isNotEmpty()) {
                        Row(
                            Modifier.padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            item.book.formats.take(4).forEachIndexed { idx, fmt ->
                                val supported = fmt.equals("PDF", ignoreCase = true) || fmt.equals("EPUB", ignoreCase = true)
                                if (idx > 0) {
                                    Text("·", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                                }
                                Text(
                                    fmt,
                                    color = if (supported) Ink.Accent else Ink.Muted,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
            item.progress?.takeIf { it.started }?.let { progress ->
                Spacer(Modifier.height(24.dp))
                val pageText = when {
                    progress.finished -> t("Finished", "Terminado")
                    progress.pageCount > 0 -> t("Page ${progress.page + 1} of ${progress.pageCount}", "Página ${progress.page + 1} de ${progress.pageCount}")
                    else -> t("Page ${progress.page + 1}", "Página ${progress.page + 1}")
                }
                Row { Text(pageText, color = Ink.Muted, style = MaterialTheme.typography.bodySmall); Spacer(Modifier.weight(1f)); Text("${(progress.fraction * 100).roundToInt()}%", color = Ink.Accent, style = MaterialTheme.typography.bodySmall) }
                LinearProgressIndicator(progress = { progress.fraction }, Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp), color = Ink.Accent, trackColor = Ink.Line, drawStopIndicator = {})
            }
            Spacer(Modifier.height(24.dp))
            val local = item.download?.state == DownloadEntity.READY
            val availableFormats = item.book.downloadFormats
            val activeFormat = if (local) item.format else item.book.defaultFormat
            if (item.book.readable || local) {
                if (local) {
                    Button({ dismiss(); vm.open(item, activeFormat) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp)) {
                        Text(
                            if (item.progress?.started == true && !item.progress.finished) t("Resume reading", "Seguir leyendo")
                            else if (activeFormat == BookFormat.EPUB) t("Read EPUB", "Leer EPUB")
                            else t("Read PDF", "Leer PDF"),
                        )
                        Spacer(Modifier.width(10.dp)); Icon(Symbols.Forward, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SecondarySheetButton(
                            label = if (activeFormat == BookFormat.EPUB) t("Share EPUB", "Compartir EPUB") else t("Share PDF", "Compartir PDF"),
                            icon = Symbols.Share,
                            description = t("Share book", "Compartir libro"),
                            modifier = Modifier.weight(1f),
                        ) {
                            dismiss()
                            onSharePdf(item)
                        }
                        SecondarySheetButton(
                            label = if (activeFormat == BookFormat.EPUB) t("Export EPUB", "Exportar EPUB") else t("Export PDF", "Exportar PDF"),
                            icon = Symbols.Export,
                            description = t("Export book to Downloads", "Exportar libro a Descargas"),
                            modifier = Modifier.weight(1f),
                        ) {
                            dismiss()
                            onExportPdf(item)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                } else if (item.download?.active == true) {
                    ActionRow(t("Cancel download", "Cancelar descarga"), Symbols.Close) { vm.cancelDownload(item.book.id); dismiss() }
                } else if (availableFormats.size > 1) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        availableFormats.forEach { fmt ->
                            val sizeLabel = fmt.bytes(item.book).takeIf { it > 0 }?.let { " · ${formatBytes(it)}" }.orEmpty()
                            Button(
                                onClick = { dismiss(); vm.open(item, fmt) },
                                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Symbols.Download, null, Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("${fmt.name}$sizeLabel", maxLines = 1)
                            }
                        }
                    }
                } else {
                    val onlyFormat = availableFormats.firstOrNull() ?: activeFormat
                    val sizeLabel = onlyFormat.bytes(item.book).takeIf { it > 0 }?.let { " · ${formatBytes(it)}" }.orEmpty()
                    Button({ dismiss(); vm.open(item, onlyFormat) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp)) {
                        Text(
                            if (item.progress?.started == true && !item.progress.finished) t("Resume reading", "Seguir leyendo")
                            else "${onlyFormat.name}$sizeLabel",
                        )
                        Spacer(Modifier.width(10.dp)); Icon(Symbols.Forward, null, Modifier.size(18.dp))
                    }
                }
                if (item.book.isLocal) {
                    ActionRow(t("Edit details", "Editar detalles"), Symbols.Edit, t("Title, author, venue, series, and tags", "Título, autor, editorial, serie y etiquetas")) { editingLocal = true }
                    ActionRow(t("Refresh metadata", "Actualizar metadatos"), Symbols.Refresh, t("Re-extract authors, abstract, and cover", "Volver a extraer autores, resumen y portada")) { vm.refreshLocalBookMetadata(item.book.id) }
                    ActionRow(t("Remove from library", "Quitar de la biblioteca"), Symbols.Delete, formatBytes(maxOf(item.book.pdfBytes, item.book.epubBytes))) { confirmRemoveLocal = true }
                } else if (local) {
                    val alternateFormat = availableFormats.firstOrNull { it != activeFormat }
                    if (alternateFormat != null) {
                        ActionRow(
                            t("Switch to ${alternateFormat.name}", "Cambiar a ${alternateFormat.name}"),
                            Symbols.Download,
                            alternateFormat.bytes(item.book).takeIf { it > 0 }?.let(::formatBytes),
                        ) { dismiss(); vm.switchFormat(item, alternateFormat) }
                    }
                    ActionRow(t("Remove download", "Eliminar descarga"), Symbols.Delete, t("Keeps your reading progress", "Conserva tu progreso de lectura")) { vm.removeDownload(item.book.id); dismiss() }
                }
            } else {
                val otherFormats = item.book.formats.filterNot { it.equals("PDF", ignoreCase = true) || it.equals("EPUB", ignoreCase = true) }
                val message = if (otherFormats.isNotEmpty()) {
                    t(
                        "PDF/EPUB unavailable · Available on server as ${otherFormats.joinToString(", ")}",
                        "PDF/EPUB no disponible · Disponible en el servidor como ${otherFormats.joinToString(", ")}",
                    )
                } else {
                    t("PDF/EPUB unavailable", "PDF/EPUB no disponible")
                }
                Text(message, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (!local && !item.book.isLocal && item.download?.path != null) ActionRow(t("Remove local copy", "Eliminar copia local"), Symbols.Delete, t("Keeps your reading progress", "Conserva tu progreso de lectura")) { vm.removeDownload(item.book.id); dismiss() }
            if (item.progress?.started == true) {
                ActionRow(t("Start again", "Empezar de nuevo"), Symbols.Restart) { dismiss(); vm.restart(item) }
                ActionRow(t("Mark as unread", "Marcar como no leído"), Symbols.Unread) { vm.unread(item.book.id); dismiss() }
            }
            if (item.book.description.isNotBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 20.dp), color = Ink.Line)
                Text(item.book.description.take(24_000), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (shelves.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 12.dp), color = Ink.Line.copy(alpha = .5f), thickness = .5.dp)
                Text(t("Shelves", "Estanterías"), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.height(6.dp))
                InlineTappableMetadataRow(
                    items = shelves.map { it.name },
                    onClickItem = { shelfName ->
                        shelves.firstOrNull { it.name == shelfName }?.let { vm.selectShelf(it.id) }
                        dismiss()
                    },
                )
            }
            if (item.book.tags.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 12.dp), color = Ink.Line.copy(alpha = .5f), thickness = .5.dp)
                Text(t("Tags", "Etiquetas"), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.height(6.dp))
                InlineTappableMetadataRow(
                    items = item.book.tags,
                    onClickItem = { tag -> vm.filter("tag", tag); dismiss() },
                )
            }
        }
    }

    if (confirmRemoveLocal) {
        AlertDialog(
            onDismissRequest = { confirmRemoveLocal = false },
            title = {
                Text(
                    if (item.format == BookFormat.EPUB) t("Remove local EPUB?", "¿Quitar el EPUB local?")
                    else t("Remove local PDF?", "¿Quitar el PDF local?"),
                )
            },
            text = {
                Text(
                    if (!folderSource.isNullOrBlank()) {
                        t(
                            "Removes \"${item.book.title}\", its reading progress, and bookmarks from Dandelion Reader. Your original file in \"$folderSource\" is kept and will reappear on rescan unless moved or removed.",
                            "Elimina \"${item.book.title}\", su progreso de lectura y sus marcadores de Dandelion Reader. El archivo original en \"$folderSource\" se conserva y volverá a aparecer al reescanear salvo que lo muevas o elimines.",
                        )
                    } else {
                        t(
                            "Removes \"${item.book.title}\", its reading progress, and bookmarks from Dandelion Reader.",
                            "Elimina \"${item.book.title}\", su progreso de lectura y sus marcadores de Dandelion Reader.",
                        )
                    },
                )
            },
            confirmButton = {
                TextButton({
                    confirmRemoveLocal = false
                    vm.removeLocalBook(item.book.id)
                    dismiss()
                }) { Text(t("Remove", "Quitar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ confirmRemoveLocal = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }

    if (editingLocal) {
        EditLocalBookMetadataDialog(
            book = item.book,
            onDismiss = { editingLocal = false },
            onSave = { title, authors, publisher, series, tags, description ->
                vm.updateLocalBookMetadata(item.book.id, title, authors, series, tags, description, publisher)
                editingLocal = false
            },
        )
    }
}

@Composable
private fun EditLocalBookMetadataDialog(
    book: BookEntity,
    onDismiss: () -> Unit,
    onSave: (title: String, authors: String, publisher: String, series: String, tags: String, description: String) -> Unit,
) {
    var title by rememberSaveable(book.id) { mutableStateOf(book.title) }
    var authors by rememberSaveable(book.id) { mutableStateOf(book.author) }
    var publisher by rememberSaveable(book.id) { mutableStateOf(book.publisher) }
    var series by rememberSaveable(book.id) { mutableStateOf(book.series) }
    var tags by rememberSaveable(book.id) { mutableStateOf(book.tags.joinToString(", ")) }
    var description by rememberSaveable(book.id) { mutableStateOf(book.description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Edit book details", "Editar detalles del libro")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                EditorialFormField(
                    value = title,
                    onValueChange = { title = it },
                    label = t("Title", "Título"),
                )
                EditorialFormField(
                    value = authors,
                    onValueChange = { authors = it },
                    label = t("Author(s) (comma-separated)", "Autor(es) (separados por comas)"),
                )
                EditorialFormField(
                    value = publisher,
                    onValueChange = { publisher = it },
                    label = t("Publisher / Venue", "Editorial / Publicación"),
                )
                EditorialFormField(
                    value = series,
                    onValueChange = { series = it },
                    label = t("Series", "Serie"),
                )
                EditorialFormField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = t("Tags (comma-separated)", "Etiquetas (separadas por comas)"),
                )
                EditorialFormField(
                    value = description,
                    onValueChange = { description = it },
                    label = t("Abstract / description", "Resumen / descripción"),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, authors, publisher, series, tags, description) },
                enabled = title.isNotBlank(),
            ) { Text(t("Save", "Guardar"), color = Ink.Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("Cancel", "Cancelar")) } },
        containerColor = Ink.Surface,
    )
}

internal data class AndroidSettingsSearchHit(
    val sectionKey: String,
    val title: String,
    val groupLabel: String,
    val keywords: String,
)

/**
 * Full-screen Editorial Folio Settings Hub & drill-down container for Android (Proposal A).
 * Uses calm typography, flat rows, and 0.5dp hairlines — zero boxed cards or pill badges.
 */
@Composable
internal fun AndroidSettingsScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    PredictiveBackContainer(onBack = onBack) {
        Surface(Modifier.fillMaxSize(), color = Ink.Background, contentColor = Ink.Text) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text, modifier = Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Ink.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.48f), thickness = 0.5.dp)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp)
                        .padding(top = 16.dp, bottom = 32.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun AndroidSettingsEyebrow(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.85.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink.Muted.copy(alpha = 0.84f),
        modifier = modifier,
    )
}

@Composable
internal fun AndroidSettingsHubRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentSubtitle: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Ink.Accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Ink.Text)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (accentSubtitle) Ink.Accent else Ink.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Symbols.Forward, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun AndroidSettingsSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val ruleColor by animateColorAsState(
        targetValue = if (focused) Ink.Accent else Ink.Line.copy(alpha = 0.7f),
        animationSpec = tween(140),
        label = "androidSettingsSearchRule",
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Symbols.Search, null, tint = if (focused) Ink.Accent else Ink.Muted, modifier = Modifier.size(17.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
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
                        .size(16.dp)
                        .clickable { onValueChange("") },
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(if (focused) 1.2.dp else 0.75.dp).background(ruleColor))
    }
}

@Composable
internal fun AndroidDimmingControlRow(
    dimming: Float,
    valueRange: ClosedFloatingPointRange<Float> = 0f..0.75f,
    onDimmingChange: (Float) -> Unit,
    onDimmingFinished: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t("Brightness dimming", "Atenuación de brillo"),
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            if (dimming > 0.005f) {
                Text(
                    t("Reset", "Restablecer"),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable {
                            onDimmingChange(0f)
                            onDimmingFinished?.invoke()
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                "${(dimming * 100).roundToInt()}%",
                color = Ink.Accent,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Slider(
            value = dimming,
            onValueChange = onDimmingChange,
            onValueChangeFinished = onDimmingFinished,
            valueRange = valueRange,
        )
    }
}

@Composable
internal fun AndroidBookReadingPreview(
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
            .height(98.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(frameBg)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when (mode) {
            ReadingMode.DOUBLE_PAGE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AndroidPreviewBookLeaf(pageBg, inkColor, if (rtlSpreads) "p. 115" else "Ch. IV", 76.dp, 68.dp)
                    AndroidPreviewBookLeaf(pageBg, inkColor, if (rtlSpreads) "Ch. IV" else "p. 115", 76.dp, 68.dp)
                }
            }
            ReadingMode.CONTINUOUS -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    AndroidPreviewBookLeaf(pageBg, inkColor, "The Quiet Atlas", 98.dp, 50.dp)
                    Box(Modifier.width(98.dp).height(18.dp).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)).background(pageBg))
                }
            }
            ReadingMode.PAPER -> {
                Box(
                    modifier = Modifier
                        .width(88.dp)
                        .height(72.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(pageBg)
                        .padding(6.dp),
                ) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.fillMaxWidth().height(3.dp).background(inkColor.copy(alpha = 0.72f)))
                            repeat(5) { Box(Modifier.fillMaxWidth(0.9f).height(2.dp).background(inkColor.copy(alpha = 0.35f))) }
                        }
                        Box(Modifier.width(0.5.dp).fillMaxHeight().background(Ink.Accent.copy(alpha = 0.55f)))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            repeat(6) { Box(Modifier.fillMaxWidth(0.85f).height(2.dp).background(inkColor.copy(alpha = 0.35f))) }
                        }
                    }
                    Box(Modifier.align(Alignment.Center).fillMaxWidth().height(0.5.dp).background(Ink.Accent.copy(alpha = 0.55f)))
                }
            }
            ReadingMode.BOOK -> {
                AndroidPreviewBookLeaf(pageBg, inkColor, "The Quiet Atlas", 86.dp, 70.dp)
            }
        }
        if (dimming > 0.005f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimming.coerceIn(0f, 0.75f))))
        }
        if (miniHud) {
            Text(
                text = "114 / 320 · 36% · 22:40",
                fontSize = 9.sp,
                color = Color(0xCCECEEE8),
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun AndroidPreviewBookLeaf(
    pageBg: Color,
    inkColor: Color,
    heading: String,
    width: Dp,
    height: Dp,
) {
    Column(
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(3.dp))
            .background(pageBg)
            .padding(horizontal = 7.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(heading, fontFamily = FontFamily.Serif, fontSize = 7.5.sp, lineHeight = 9.sp, color = inkColor, maxLines = 1)
        Box(Modifier.fillMaxWidth(0.92f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.84f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.88f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
        Box(Modifier.fillMaxWidth(0.64f).height(2.dp).clip(CircleShape).background(inkColor.copy(alpha = 0.42f)))
    }
}

@Composable
internal fun AndroidMangaReadingPreview(
    mode: MangaReaderMode,
    background: MangaBackground,
    dimming: Float,
    rtlSpreads: Boolean,
    miniHud: Boolean,
) {
    val canvasBg = when (background) {
        MangaBackground.INK -> Ink.Background
        MangaBackground.DARK_INK -> Color(0xFF0D1011)
        MangaBackground.BLACK -> Color.Black
        MangaBackground.GRAY -> Color(0xFF1E2224)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(98.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(canvasBg)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when (mode) {
            MangaReaderMode.WEBTOON -> {
                Column(
                    modifier = Modifier.width(88.dp).fillMaxHeight().background(Color(0xFFF1F2EE)).padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFFD7DCD9)).border(1.dp, Color(0xFF1E2224)))
                    Box(Modifier.fillMaxWidth().weight(1.3f).background(Color(0xFFC9D0CD)).border(1.dp, Color(0xFF1E2224)))
                }
            }
            MangaReaderMode.DOUBLE_PAGE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    AndroidPreviewMangaLeaf(if (rtlSpreads) "2" else "1")
                    AndroidPreviewMangaLeaf(if (rtlSpreads) "1" else "2")
                }
            }
            MangaReaderMode.PAGED_RTL -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("←", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    AndroidPreviewMangaLeaf("RTL")
                }
            }
            MangaReaderMode.PAGED_LTR -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AndroidPreviewMangaLeaf("LTR")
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
                fontSize = 9.sp,
                color = Color(0xCCECEEE8),
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun AndroidPreviewMangaLeaf(badge: String) {
    Column(
        modifier = Modifier
            .width(62.dp)
            .height(72.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFFF3F3F0))
            .padding(3.dp),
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
            Text(badge, fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF2B3133))
        }
        Row(Modifier.fillMaxWidth().weight(1.1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFC8D0CD)).border(1.dp, Color(0xFF1D2022)))
            Box(Modifier.weight(0.75f).fillMaxHeight().background(Color(0xFFDCE1DF)).border(1.dp, Color(0xFF1D2022)))
        }
    }
}

@Composable
fun SettingsSheet(
    vm: LibraryViewModel,
    shelfmarkVm: ShelfmarkViewModel,
    stats: LibraryStats,
    history: ReadingHistorySummary = ReadingHistorySummary(),
    onOpenStats: () -> Unit = {},
    onOpenLocalPdf: () -> Unit = {},
    onAddLocalFolder: () -> Unit = {},
    dismiss: () -> Unit,
) {
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val servers by vm.servers.collectAsStateWithLifecycle()
    val localFolders by vm.localFolders.collectAsStateWithLifecycle()
    val shelfmarkConnection by shelfmarkVm.connection.collectAsStateWithLifecycle()
    val shelfmarkSources by shelfmarkVm.sources.collectAsStateWithLifecycle()
    val openRouterConfig by vm.openRouterConfig.collectAsStateWithLifecycle()
    val updater = (LocalContext.current.applicationContext as? DandelionApplication)?.appUpdater
    val updateState = updater?.state?.collectAsStateWithLifecycle()?.value ?: AppUpdateState.Idle
    val lang = LocalAppLanguage.current

    var activeSection by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var confirmRemoveAll by remember { mutableStateOf(false) }
    var confirmRemoveFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }
    var showOpenRouterSheet by rememberSaveable { mutableStateOf(false) }

    val searchCatalog = remember(lang) {
        listOf(
            AndroidSettingsSearchHit("reading", tr("Default reading mode & page appearance", "Modo de lectura y aspecto de página", lang), tr("Reading", "Lectura", lang), "mode continuous paged paper double sepia dark night"),
            AndroidSettingsSearchHit("reading", tr("Brightness dimming, tap zones & crop margins", "Brillo, zonas táctiles y recorte de márgenes", lang), tr("Reading", "Lectura", lang), "brightness dimming tap zones crop margins double landscape rtl awake"),
            AndroidSettingsSearchHit("sources", tr("Local files, watched folders & rescan", "Archivos locales, carpetas y reescaneo", lang), tr("Local files & sources", "Archivos y fuentes", lang), "local book folder import pdf epub rescan"),
            AndroidSettingsSearchHit("sources", tr("Calibre-Web, Shelfmark & downloads", "Calibre-Web, Shelfmark y descargas", lang), tr("Local files & sources", "Archivos y fuentes", lang), "calibre opds shelfmark server remove downloads"),
            AndroidSettingsSearchHit("ai", tr("OpenRouter AI Assistant & model", "Asistente IA OpenRouter y modelo", lang), tr("AI Assistant", "Asistente IA", lang), "ai openrouter api key model claude gemini python web"),
            AndroidSettingsSearchHit("appearance", tr("App theme, language & mini-HUD", "Tema de la app, idioma y mini-HUD", lang), tr("Appearance & HUD", "Apariencia y HUD", lang), "theme green purple oled dark ocean light language english español volume keys hud haptic"),
            AndroidSettingsSearchHit("updates", tr("Check for updates & version info", "Buscar actualizaciones y versión", lang), tr("Updates & about", "Actualizaciones", lang), "update github release version about"),
        )
    }

    val currentTitle = when (activeSection) {
        "reading" -> t("Reading", "Lectura")
        "sources" -> t("Local files & sources", "Archivos y fuentes")
        "ai" -> t("AI Assistant", "Asistente IA")
        "appearance" -> t("Appearance & HUD", "Apariencia y HUD")
        "updates" -> t("Updates & about", "Actualizaciones")
        else -> t("Book settings", "Ajustes de libros")
    }

    AndroidSettingsScaffold(
        title = currentTitle,
        onBack = {
            if (activeSection != null) activeSection = null else dismiss()
        },
    ) {
        when (activeSection) {
            null -> {
                AndroidSettingsSearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = t("Search settings…", "Buscar ajustes…"),
                )
                Spacer(Modifier.height(14.dp))

                val trimmed = searchQuery.trim()
                if (trimmed.isNotEmpty()) {
                    val needle = normalizeSearch(trimmed)
                    val hits = searchCatalog.filter { normalizeSearch("${it.title} ${it.groupLabel} ${it.keywords}").contains(needle) }
                    if (hits.isEmpty()) {
                        Text(
                            t("No settings matching \"$trimmed\"", "No hay ajustes que coincidan con «$trimmed»"),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        hits.forEachIndexed { idx, hit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        activeSection = hit.sectionKey
                                        searchQuery = ""
                                    }
                                    .padding(vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(hit.title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                                    Text(hit.groupLabel, style = MaterialTheme.typography.bodySmall, color = Ink.Accent)
                                }
                                Icon(Symbols.Forward, null, tint = Ink.Muted, modifier = Modifier.size(16.dp))
                            }
                            if (idx < hits.lastIndex) {
                                HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                            }
                        }
                    }
                } else {
                    // Calm hairline-framed Reading Snapshot (zero heavy box)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenStats)
                            .padding(vertical = 10.dp),
                    ) {
                        if (stats.total > 0) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                StatCell(stats.total.toString(), t("Books", "Libros"), Modifier.weight(1f))
                                StatCell(stats.reading.toString(), t("Reading", "Leyendo"), Modifier.weight(1f))
                                StatCell(stats.finished.toString(), t("Finished", "Terminados"), Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Symbols.History, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(10.dp))
                            val historyHint = when {
                                history.totalDurationMs > 0L && history.streakDays > 0 ->
                                    t(
                                        "${formatReadingDuration(history.totalDurationMs)} read · ${history.streakDays}d streak",
                                        "${formatReadingDuration(history.totalDurationMs)} de lectura · racha de ${history.streakDays}d",
                                    )
                                history.totalDurationMs > 0L ->
                                    t(
                                        "${formatReadingDuration(history.totalDurationMs)} read · ${history.totalPagesRead} pages",
                                        "${formatReadingDuration(history.totalDurationMs)} de lectura · ${history.totalPagesRead} páginas",
                                    )
                                else -> t("Reading statistics & history", "Estadísticas e historial de lectura")
                            }
                            Text(historyHint, Modifier.weight(1f), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Symbols.Forward, t("Open reading history", "Abrir historial de lectura"), Modifier.size(15.dp), tint = Ink.Accent)
                        }
                    }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.48f), thickness = 0.5.dp)

                    val readingSub = buildList {
                        add(preferences.mode.localizedLabel())
                        add(preferences.pageTheme.localizedLabel())
                        if (preferences.pdfDimming > 0.005f) add("${(preferences.pdfDimming * 100).roundToInt()}%")
                    }.joinToString(" · ")
                    val sourcesSub = buildList {
                        if (localFolders.isNotEmpty()) add(if (localFolders.size == 1) t("1 folder", "1 carpeta") else t("${localFolders.size} folders", "${localFolders.size} carpetas"))
                        connection?.displayName?.let(::add)
                        shelfmarkConnection?.displayName?.let(::add)
                        if (isEmpty()) add(t("Local files, Calibre-Web & Shelfmark", "Archivos locales, Calibre-Web y Shelfmark"))
                    }.joinToString(" · ")
                    val aiSub = if (openRouterConfig.isConfigured) openRouterConfig.displayModel else t("Not configured", "Sin configurar")
                    val appearanceSub = "${preferences.appTheme.localizedLabel()} · ${preferences.appLanguage.nativeLabel}"
                    val updateSub = when (updateState) {
                        is AppUpdateState.UpdateAvailable -> t("v${updateState.release.version} available", "v${updateState.release.version} disponible")
                        is AppUpdateState.Downloading -> t("Downloading…", "Descargando…")
                        else -> "v${BuildConfig.VERSION_NAME} · ${t("Check for updates", "Buscar actualizaciones")}"
                    }

                    AndroidSettingsHubRow(Symbols.Book, t("Reading", "Lectura"), readingSub) { activeSection = "reading" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.Folder, t("Local files & sources", "Archivos y fuentes"), sourcesSub) { activeSection = "sources" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.Sparkle, t("AI Assistant", "Asistente IA"), aiSub, accentSubtitle = openRouterConfig.isConfigured) { activeSection = "ai" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.Contrast, t("Appearance & HUD", "Apariencia y HUD"), appearanceSub) { activeSection = "appearance" }
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.38f), thickness = 0.5.dp)
                    AndroidSettingsHubRow(Symbols.CloudUpdate, t("Updates & about", "Actualizaciones"), updateSub, accentSubtitle = updateState is AppUpdateState.UpdateAvailable) { activeSection = "updates" }
                }
            }

            "reading" -> {
                AndroidBookReadingPreview(
                    mode = preferences.mode,
                    pageTheme = preferences.pageTheme,
                    dimming = preferences.pdfDimming,
                    rtlSpreads = preferences.pdfDoublePageRtl,
                    miniHud = preferences.readerMiniHud,
                )
                Spacer(Modifier.height(20.dp))
                AndroidSettingsEyebrow(t("Default reading mode", "Modo de lectura predeterminado"))
                Spacer(Modifier.height(8.dp))
                ModePicker(preferences.mode, vm::mode)

                Spacer(Modifier.height(20.dp))
                AndroidSettingsEyebrow(t("Page appearance", "Aspecto de página"))
                Spacer(Modifier.height(8.dp))
                PageThemePicker(preferences.pageTheme, vm::pageTheme)

                Spacer(Modifier.height(20.dp))
                AndroidDimmingControlRow(
                    dimming = preferences.pdfDimming,
                    onDimmingChange = vm::pdfDimming,
                )

                HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
                AndroidSettingsEyebrow(t("Behavior & comfort", "Comportamiento y comodidad"))
                Spacer(Modifier.height(4.dp))
                ReaderSettingsSwitchRow(t("Tap zones", "Zonas táctiles"), t("Tap left/right edges to turn pages", "Pulsa los bordes izquierdo o derecho para pasar página"), preferences.pdfTapZones, vm::pdfTapZones)
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(t("Crop white margins", "Recortar márgenes blancos"), t("Trim empty page borders while reading", "Recorta los bordes vacíos de la página al leer"), preferences.cropMargins, vm::cropMargins)
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(t("Double-page in landscape", "Doble página en horizontal"), t("Auto-pair pages side-by-side on wide screens", "Empareja páginas automáticamente en pantallas anchas"), preferences.pdfDoublePageLandscape, vm::pdfDoublePageLandscape)
                if (preferences.mode == ReadingMode.DOUBLE_PAGE || preferences.pdfDoublePageLandscape) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                    ReaderSettingsSwitchRow(t("Right-to-left spreads", "Doble página de derecha a izquierda"), t("Order paired pages right to left", "Ordena las páginas emparejadas de derecha a izquierda"), preferences.pdfDoublePageRtl, vm::pdfDoublePageRtl)
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                ReaderSettingsSwitchRow(t("Keep screen awake", "Mantener pantalla encendida"), t("Prevent display sleep while reading", "Evita que la pantalla se apague mientras lees"), preferences.keepAwake, vm::keepAwake)
            }

            "sources" -> {
                AndroidSettingsEyebrow(t("Local files & folders", "Archivos y carpetas locales"))
                Spacer(Modifier.height(8.dp))
                if (localFolders.isEmpty()) {
                    Text(
                        t(
                            "Import individual PDF or EPUB files, or add a folder to scan subfolders automatically when pulling down to refresh.",
                            "Importa archivos PDF o EPUB individuales, o añade una carpeta para escanear subcarpetas automáticamente al deslizar para actualizar.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(6.dp))
                } else {
                    localFolders.forEachIndexed { idx, folder ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Symbols.Folder, null, Modifier.size(19.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(folder.displayName, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val countText = LocalFolderSupport.formatBookCount(folder.bookCount, lang)
                                val subtitle = folder.lastError ?: listOf(countText, folder.pathLabel).filter { it.isNotBlank() }.joinToString(" · ")
                                Text(subtitle, color = if (folder.lastError != null) Ink.Error else Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { confirmRemoveFolder = folder }) {
                                Icon(Symbols.Delete, t("Remove folder", "Quitar carpeta"), Modifier.size(18.dp), tint = Ink.Muted)
                            }
                        }
                        if (idx < localFolders.lastIndex) {
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                }
                ActionRow(
                    t("Import local book", "Importar libro local"),
                    Symbols.File,
                    t("Open PDF or EPUB files from this device", "Abre archivos PDF o EPUB desde este dispositivo"),
                ) { onOpenLocalPdf() }
                ActionRow(
                    t("Add local folder", "Añadir carpeta local"),
                    Symbols.FolderAdd,
                    t("Scan a folder and subfolders for PDFs & EPUBs", "Escanea una carpeta y subcarpetas con PDF y EPUB"),
                ) { onAddLocalFolder() }
                if (localFolders.isNotEmpty()) {
                    ActionRow(
                        t("Rescan local folders", "Reescanear carpetas locales"),
                        Symbols.Refresh,
                        t("Also runs when pulling down in Library", "También se ejecuta al deslizar en la Biblioteca"),
                    ) { dismiss(); vm.rescanLocalFolders() }
                }

                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)

                AndroidSettingsEyebrow(t("Library & servers", "Biblioteca y servidores"))
                Spacer(Modifier.height(10.dp))
                if (connection == null) {
                    Text(t("No Calibre-Web server connected", "Ningún servidor Calibre-Web conectado"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    ActionRow(t("Connect Calibre-Web", "Conectar Calibre-Web"), Symbols.Server) { dismiss(); vm.addServer(true) }
                } else {
                    if (servers.size > 1) {
                        servers.forEach { server ->
                            val active = server.id == connection?.id
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.selectServer(server.id); dismiss() }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(server.displayName, color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val routeHint = if (server.allRoutes.size > 1) t("${server.endpoint} · ${server.allRoutes.size} routes", "${server.endpoint} · ${server.allRoutes.size} rutas") else server.endpoint
                                    Text(routeHint, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (active) Icon(Symbols.Check, t("Active server", "Servidor activo"), Modifier.size(18.dp), tint = Ink.Accent)
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Ink.Accent))
                            Text(connection?.displayName.orEmpty(), color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                        }
                        val endpointLine = connection?.let { c ->
                            if (c.allRoutes.size > 1) t("${c.endpoint} · ${c.allRoutes.size} routes", "${c.endpoint} · ${c.allRoutes.size} rutas") else c.endpoint
                        }.orEmpty()
                        Text(endpointLine, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        if (!connection?.username.isNullOrBlank()) {
                            Text(connection?.username.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    ActionRow(t("Edit Calibre-Web server", "Editar servidor Calibre-Web"), Symbols.Server) { dismiss(); vm.editConnection(true) }
                    ActionRow(t("Add Calibre-Web server", "Añadir servidor Calibre-Web"), Symbols.Add) { dismiss(); vm.addServer(true) }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
                if (shelfmarkConnection == null) {
                    ActionRow(
                        t("Connect Shelfmark", "Conectar Shelfmark"),
                        Symbols.Browse,
                        t("Search and send books straight to Calibre-Web-Automated", "Busca y envía libros directamente a Calibre-Web-Automated"),
                    ) { dismiss(); shelfmarkVm.editConnection(true) }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(Ink.Accent))
                        Text(shelfmarkConnection?.displayName.orEmpty(), color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(shelfmarkConnection?.normalizedEndpoint.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    if (shelfmarkSources.isNotEmpty()) {
                        Text(shelfmarkSources.joinToString(" · ") { it.displayName }, color = Ink.Accent.copy(alpha = .9f), style = MaterialTheme.typography.bodySmall)
                    }
                    ActionRow(t("Edit Shelfmark", "Editar Shelfmark"), Symbols.Browse) { dismiss(); shelfmarkVm.editConnection(true) }
                }

                if (stats.removableDownloadsCount > 0 && connection != null) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Ink.Line.copy(alpha = 0.42f), thickness = 0.5.dp)
                    val noun = if (stats.removableDownloadsCount == 1) t("book", "libro") else t("books", "libros")
                    ActionRow(t("Remove all downloads", "Eliminar todas las descargas"), Symbols.Delete, "${stats.removableDownloadsCount} $noun · ${formatBytes(stats.removableDownloadsBytes)}") { confirmRemoveAll = true }
                }
            }

            "ai" -> {
                AndroidSettingsEyebrow(t("OpenRouter provider", "Proveedor OpenRouter"))
                Spacer(Modifier.height(10.dp))
                if (!openRouterConfig.isConfigured) {
                    Text(
                        t(
                            "Explain selected passages, attach native PDF pages, run Python, and search the web via OpenRouter.",
                            "Explica pasajes seleccionados, adjunta páginas PDF nativas, ejecuta Python y busca en la web con OpenRouter.",
                        ),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    ActionRow(t("Configure OpenRouter", "Configurar OpenRouter"), Symbols.Sparkle) {
                        showOpenRouterSheet = true
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Ink.Accent))
                        Text(openRouterConfig.displayModel, color = Ink.Text, style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(openRouterConfig.modelSlug, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    ActionRow(t("Edit OpenRouter model & key", "Editar modelo y clave de OpenRouter"), Symbols.Sparkle) {
                        showOpenRouterSheet = true
                    }
                }
            }

            "appearance" -> {
                GlobalAppearanceSection(
                    prefs = preferences,
                    onSelectTheme = vm::appTheme,
                    onSelectLanguage = vm::appLanguage,
                    onVolumeKeyNav = vm::volumeKeyNavigation,
                    onReaderMiniHud = vm::readerMiniHud,
                    onHapticChapterSwipe = vm::hapticChapterSwipe,
                )
            }

            "updates" -> {
                if (updater != null) {
                    CheckForUpdatesRow(
                        state = updateState,
                        currentVersion = BuildConfig.VERSION_NAME,
                        onCheck = updater::checkForUpdates,
                        onInstall = updater::downloadAndInstall,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                }
                AboutSettingsSection()
            }
        }
    }

    if (confirmRemoveAll) {
        AlertDialog(
            onDismissRequest = { confirmRemoveAll = false },
            title = { Text(t("Remove all downloads?", "¿Eliminar todas las descargas?")) },
            text = {
                Text(
                    t(
                        "Frees ${formatBytes(stats.removableDownloadsBytes)} on this device. Local imported PDFs and your reading progress will be kept.",
                        "Libera ${formatBytes(stats.removableDownloadsBytes)} en este dispositivo. Los PDF locales importados y tu progreso de lectura se conservarán.",
                    ),
                )
            },
            confirmButton = {
                TextButton({ confirmRemoveAll = false; vm.removeAllDownloads(); dismiss() }) {
                    Text(t("Remove", "Eliminar"), color = Ink.Error)
                }
            },
            dismissButton = { TextButton({ confirmRemoveAll = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }

    confirmRemoveFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { confirmRemoveFolder = null },
            title = { Text(t("Remove local folder?", "¿Quitar carpeta local?")) },
            text = {
                Text(
                    t(
                        "Stops scanning \"${folder.displayName}\" on refresh and removes its books from Dandelion Reader. Your original files are never deleted and reading progress is kept.",
                        "Deja de escanear \"${folder.displayName}\" al actualizar y quita sus libros de Dandelion Reader. Tus archivos originales nunca se eliminan y tu progreso de lectura se conserva.",
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    confirmRemoveFolder = null
                    vm.removeLocalFolder(folder.id)
                }) {
                    Text(t("Remove", "Quitar"), color = Ink.Error)
                }
            },
            dismissButton = { TextButton({ confirmRemoveFolder = null }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }

    if (showOpenRouterSheet) {
        OpenRouterSettingsSheet(
            config = openRouterConfig,
            onSave = vm::saveOpenRouterConfig,
            onClear = vm::clearOpenRouterConfig,
            dismiss = { showOpenRouterSheet = false },
        )
    }
}

@Composable
fun OpenRouterSettingsSheet(
    config: OpenRouterConfig,
    onSave: (OpenRouterConfig) -> Unit,
    onClear: () -> Unit,
    dismiss: () -> Unit,
) {
    ReaderSheet(dismiss = dismiss, fixedHeight = true) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = t("OpenRouter AI Assistant", "Asistente IA OpenRouter"),
                style = MaterialTheme.typography.headlineMedium,
                color = Ink.Text,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            OpenRouterConfigPanel(
                currentConfig = config,
                onSave = onSave,
                onClear = onClear,
                onDismiss = dismiss,
                securityHint = t(
                    "Encrypted locally with Android Keystore AES-GCM.",
                    "Cifrada localmente con Android Keystore AES-GCM.",
                ),
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
fun PageThemePicker(selected: PageTheme, onSelect: (PageTheme) -> Unit) {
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
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 50.dp)
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(theme) }
                    .semantics { this.selected = active }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                PageThemeSwatch(theme, active)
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
            if (idx < PageTheme.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
fun PageThemeSwatch(theme: PageTheme, active: Boolean) {
    val fill = when (theme) {
        PageTheme.ORIGINAL -> Color(0xFFF3F3EE)
        PageTheme.SEPIA -> Color(0xFFEBD9B7)
        PageTheme.DARK -> Color(0xFF1C2224)
        PageTheme.NIGHT -> Color(0xFF0A0B0C)
    }
    val ring = when {
        active -> Ink.Accent
        theme == PageTheme.NIGHT -> Ink.Warm.copy(alpha = .65f)
        else -> Ink.Line
    }
    Box(Modifier.size(14.dp).clip(CircleShape).background(fill).border(1.2.dp, ring, CircleShape))
}

@Composable
internal fun GlobalAppearanceSection(
    prefs: AppPreferences,
    onSelectTheme: (AppTheme) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit = {},
    onVolumeKeyNav: (Boolean) -> Unit,
    onReaderMiniHud: (Boolean) -> Unit,
    onHapticChapterSwipe: (Boolean) -> Unit,
) {
    AndroidSettingsEyebrow(t("App theme", "Tema de la aplicación"))
    Spacer(Modifier.height(10.dp))
    AppThemePicker(prefs.appTheme, onSelectTheme)
    Spacer(Modifier.height(20.dp))
    AndroidSettingsEyebrow(t("Language", "Idioma"))
    Spacer(Modifier.height(10.dp))
    AppLanguagePicker(prefs.appLanguage, onSelectLanguage)
    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
    AndroidSettingsEyebrow(t("Controls & HUD", "Controles y HUD"))
    Spacer(Modifier.height(6.dp))
    ReaderSettingsSwitchRow(
        title = t("Volume-key page turning", "Pasar página con los botones de volumen"),
        subtitle = t("Turn pages or scroll with hardware volume buttons", "Pasa página o desplázate con los botones físicos de volumen"),
        checked = prefs.volumeKeyNavigation,
        onCheckedChange = onVolumeKeyNav,
    )
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
    ReaderSettingsSwitchRow(
        title = t("Always-on mini-HUD", "Mini-HUD siempre visible"),
        subtitle = t("Show subtle page, clock, and battery strip while reading", "Muestra una discreta barra con página, hora y batería al leer"),
        checked = prefs.readerMiniHud,
        onCheckedChange = onReaderMiniHud,
    )
    HorizontalDivider(color = Ink.Line.copy(alpha = 0.3f), thickness = 0.5.dp)
    ReaderSettingsSwitchRow(
        title = t("Haptic feedback on chapter swipe", "Vibración al deslizar capítulos"),
        subtitle = t("Subtle vibration when swiping a chapter to mark read", "Vibración sutil al deslizar un capítulo para marcarlo como leído"),
        checked = prefs.hapticChapterSwipe,
        onCheckedChange = onHapticChapterSwipe,
    )
}

@Composable
fun GlobalSettingsSection(
    prefs: AppPreferences,
    onSelectTheme: (AppTheme) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit = {},
    onVolumeKeyNav: (Boolean) -> Unit,
    onReaderMiniHud: (Boolean) -> Unit,
    onHapticChapterSwipe: (Boolean) -> Unit,
    updater: AndroidAppUpdater? = (LocalContext.current.applicationContext as? DandelionApplication)?.appUpdater,
) {
    GlobalAppearanceSection(
        prefs = prefs,
        onSelectTheme = onSelectTheme,
        onSelectLanguage = onSelectLanguage,
        onVolumeKeyNav = onVolumeKeyNav,
        onReaderMiniHud = onReaderMiniHud,
        onHapticChapterSwipe = onHapticChapterSwipe,
    )
    if (updater != null) {
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
        val updateState by updater.state.collectAsStateWithLifecycle()
        CheckForUpdatesRow(
            state = updateState,
            currentVersion = BuildConfig.VERSION_NAME,
            onCheck = updater::checkForUpdates,
            onInstall = updater::downloadAndInstall,
        )
    }
}

@Composable
fun AppLanguagePicker(selected: AppLanguage, onSelect: (AppLanguage) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
            .height(IntrinsicSize.Min),
    ) {
        AppLanguage.entries.forEachIndexed { idx, lang ->
            val active = lang == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 44.dp)
                    .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(lang) }
                    .semantics { this.selected = active }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    lang.nativeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) Ink.Accent else Ink.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < AppLanguage.entries.lastIndex) {
                VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
fun CheckForUpdatesRow(
    state: AppUpdateState,
    currentVersion: String,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
) {
    val subtitle = when (state) {
        AppUpdateState.Idle -> t("Version $currentVersion · Tap to check", "Versión $currentVersion · Pulsa para comprobar")
        AppUpdateState.Checking -> t("Checking GitHub releases…", "Comprobando versiones en GitHub…")
        is AppUpdateState.UpToDate -> t("Up to date (v${state.currentVersion})", "Actualizado (v${state.currentVersion})")
        is AppUpdateState.UpdateAvailable -> t("v${state.release.version} available · Tap cloud to update", "v${state.release.version} disponible · Pulsa la nube para actualizar")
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
                .clickable(enabled = !state.isBusy, onClick = onCheck)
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
        UpdateCloudButton(
            state = state,
            onClick = onInstall,
        )
    }
}

@Composable
fun UpdateCloudButton(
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
        label = "updateRingProgress",
    )

    val checkingRotation = if (state is AppUpdateState.Checking) {
        val infinite = rememberInfiniteTransition(label = "updateCheckSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "updateCheckAngle",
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
        ringProgress != null -> t("Updating application", "Actualizando la aplicación")
        state is AppUpdateState.Checking -> t("Checking for updates", "Buscando actualizaciones")
        else -> t("No update available", "No hay actualizaciones disponibles")
    }

    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .then(
                if (canClick) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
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
fun AboutSettingsSection() {
    AndroidSettingsEyebrow(t("About", "Acerca de"))
    Spacer(Modifier.height(8.dp))
    Text("Dandelion Reader", style = MaterialTheme.typography.titleMedium, color = Ink.Text)
    Spacer(Modifier.height(3.dp))
    Text(t("Version ${BuildConfig.VERSION_NAME}", "Versión ${BuildConfig.VERSION_NAME}"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun AppThemePicker(selected: AppTheme, onSelect: (AppTheme) -> Unit) {
    val rows = remember { AppTheme.entries.chunked(3) }
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
    ) {
        rows.forEachIndexed { rowIdx, rowThemes ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                rowThemes.forEachIndexed { colIdx, theme ->
                    val active = theme == selected
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 52.dp)
                            .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable(role = Role.Tab) { onSelect(theme) }
                            .semantics { this.selected = active }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        AppThemeSwatch(theme, active)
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
                    if (colIdx < rowThemes.lastIndex) {
                        VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
            if (rowIdx < rows.lastIndex) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
            }
        }
    }
}

@Composable
fun AppThemeSwatch(theme: AppTheme, active: Boolean) {
    val p = paletteFor(theme)
    val ring = if (active) Ink.Accent else p.line
    Box(
        Modifier
            .size(16.dp)
            .clip(CircleShape)
            .background(p.background)
            .border(1.4.dp, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(p.accent),
        )
    }
}

@Composable
fun ReaderSettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun ReadingStatsSheet(
    history: ReadingHistorySummary,
    books: List<LibraryBook>,
    onOpenBook: (LibraryBook) -> Unit,
    onClearHistory: () -> Unit,
    allSessions: List<ReadingSessionEntity>? = null,
    onOpenMangaSeries: ((String) -> Unit)? = null,
    dismiss: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    var filterMode by rememberSaveable { mutableStateOf("all") } // "all", "books", "manga"
    val lang = LocalAppLanguage.current
    val rawSessions = allSessions ?: history.recentSessions
    val hasMangaSessions = remember(rawSessions) { rawSessions.any { it.bookId.startsWith("manga:") } }
    val hasBookSessions = remember(rawSessions) { rawSessions.any { !it.bookId.startsWith("manga:") } }
    val activeSummary = remember(history, allSessions, filterMode, lang) {
        if (allSessions == null && filterMode == "all") {
            summarizeReadingHistory(history.recentSessions, lang = lang).copy(
                totalDurationMs = history.totalDurationMs,
                weekDurationMs = history.weekDurationMs,
                totalPagesRead = history.totalPagesRead,
                streakDays = history.streakDays,
            )
        } else {
            val base = allSessions ?: history.recentSessions
            val filtered = if (filterMode == "all") base else base.filter { s ->
                val isManga = s.bookId.startsWith("manga:")
                if (filterMode == "manga") isManga else !isManga
            }
            summarizeReadingHistory(filtered, lang = lang)
        }
    }
    val booksById = remember(books) { books.associateBy { it.book.id } }
    val fallbackDaily = remember(lang) { summarizeReadingHistory(emptyList(), lang = lang).daily }
    val chartDays = remember(activeSummary.daily, fallbackDaily) {
        if (activeSummary.daily.size == 7) activeSummary.daily else fallbackDaily
    }
    val maxDayMs = remember(chartDays) { chartDays.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L }
    val todayKey = remember { localDayKey(System.currentTimeMillis()) }

    ReaderSheet(dismiss = dismiss, fixedHeight = true) {
        Text(t("Reading history", "Historial de lectura"), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 10.dp))
        if (allSessions != null && (hasMangaSessions || hasBookSessions)) {
            EditorialEqualTabBar(
                tabs = listOf(
                    EditorialTab("all", t("All", "Todo")),
                    EditorialTab("books", t("Books", "Libros")),
                    EditorialTab("manga", "Manga"),
                ),
                selectedKey = filterMode,
                onSelect = { filterMode = it },
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 14.dp),
            )
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Row(
                Modifier.fillMaxWidth().background(Ink.Raised.copy(alpha = .55f), RoundedCornerShape(14.dp)).padding(vertical = 14.dp, horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                StatCell(formatReadingDuration(activeSummary.totalDurationMs), t("Total time", "Tiempo total"), Modifier.weight(1f))
                StatCell(if (activeSummary.streakDays > 0) "${activeSummary.streakDays}d" else "0d", t("Streak", "Racha"), Modifier.weight(1f))
                StatCell(activeSummary.totalPagesRead.toString(), t("Pages", "Páginas"), Modifier.weight(1f))
            }

            SectionLabel(t("Last 7 days", "Últimos 7 días"))
            Column(
                Modifier.fillMaxWidth().background(Ink.Raised.copy(alpha = .55f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 14.dp),
            ) {
                Row(Modifier.fillMaxWidth().height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("This week", "Esta semana"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(formatReadingDuration(activeSummary.weekDurationMs), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().height(86.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val maxBarHeightDp = 62.dp
                    chartDays.forEach { day ->
                        val isToday = day.dayKey == todayKey
                        val fraction = if (day.durationMs > 0L) (day.durationMs.toFloat() / maxDayMs).coerceIn(0.14f, 1f) else 0f
                        val barHeight = if (fraction > 0f) maxBarHeightDp * fraction else 5.dp
                        Column(
                            Modifier.weight(1f).height(86.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            Box(
                                Modifier.fillMaxWidth().height(maxBarHeightDp),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                Box(
                                    Modifier
                                        .width(14.dp)
                                        .height(barHeight)
                                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                        .background(if (fraction > 0f) (if (isToday) Ink.Accent else Ink.Accent.copy(alpha = .55f)) else Ink.Line.copy(alpha = .7f)),
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                day.label,
                                color = if (isToday) Ink.Accent else Ink.Muted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                modifier = Modifier.height(18.dp),
                            )
                        }
                    }
                }
            }

            SectionLabel(t("Recent sessions", "Sesiones recientes"))
            if (activeSummary.recentSessions.isEmpty()) {
                Text(
                    t(
                        "No reading sessions recorded yet. Open a PDF or manga chapter and read for a bit to start tracking your history.",
                        "Todavía no hay sesiones de lectura registradas. Abre un PDF o un capítulo de manga y lee un rato para empezar a registrar tu historial.",
                    ),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                activeSummary.recentSessions.forEachIndexed { index, session ->
                    val isManga = session.bookId.startsWith("manga:")
                    val book = if (!isManga) booksById[session.bookId] else null
                    val mangaSeriesId = if (isManga) session.bookId.removePrefix("manga:") else null
                    val clickableMod = when {
                        book != null -> Modifier.clickable { onOpenBook(book) }
                        mangaSeriesId != null && onOpenMangaSeries != null -> Modifier.clickable { onOpenMangaSeries(mangaSeriesId) }
                        else -> Modifier
                    }
                    Row(
                        Modifier.fillMaxWidth().then(clickableMod).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(session.bookTitle, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            val pageUnit = if (session.pagesRead == 1) t("page", "página") else t("pages", "páginas")
                            val range = when {
                                isManga && (session.endPage < session.startPage || session.pagesRead > (session.endPage - session.startPage + 1)) ->
                                    "${session.pagesRead} $pageUnit"
                                session.startPage == session.endPage -> t("Page ${session.endPage + 1}", "Página ${session.endPage + 1}")
                                session.endPage < session.startPage -> "${session.pagesRead} $pageUnit"
                                else -> t("Pages ${session.startPage + 1}–${session.endPage + 1}", "Páginas ${session.startPage + 1}–${session.endPage + 1}")
                            }
                            Text("$range · ${formatReadingDuration(session.durationMs)}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(formatSessionDate(session.endedAt, lang), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (index < activeSummary.recentSessions.lastIndex) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = .5f), thickness = .5.dp)
                    }
                }
                Spacer(Modifier.height(14.dp))
                TextButton(
                    onClick = { confirmClear = true },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text(t("Clear reading history", "Borrar historial de lectura"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(t("Clear reading history?", "¿Borrar el historial de lectura?")) },
            text = {
                Text(
                    t(
                        "Removes recorded reading sessions and streaks. Your current page in each book will be kept.",
                        "Elimina las sesiones de lectura y las rachas registradas. Se conservará tu página actual en cada libro.",
                    ),
                )
            },
            confirmButton = {
                TextButton({ confirmClear = false; onClearHistory() }) { Text(t("Clear", "Borrar"), color = Ink.Error) }
            },
            dismissButton = { TextButton({ confirmClear = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}

private fun formatSessionDate(epochMs: Long, lang: AppLanguage): String =
    formatLocalizedRelativeDate(epochMs, includeYear = false, lang = lang)

@Composable
private fun StatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Ink.Text, style = MaterialTheme.typography.titleMedium)
        Text(label, color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Uniform hairline-divided selector for ReadingMode:
 * - 3 modes (EPUB): single 1x3 equal-width row (icon over label) so every option has identical width.
 * - 4 modes (PDF): balanced 2x2 equal-width grid with internal hairlines and zero stretched orphan rows.
 */
@Composable
fun ModePicker(
    selected: ReadingMode,
    onSelect: (ReadingMode) -> Unit,
    modes: List<ReadingMode> = ReadingMode.entries,
) {
    val shape = RoundedCornerShape(8.dp)
    if (modes.size <= 3) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape)
                .height(IntrinsicSize.Min),
        ) {
            modes.forEachIndexed { idx, mode ->
                val active = mode == selected
                val icon = when (mode) {
                    ReadingMode.CONTINUOUS -> Symbols.Continuous
                    ReadingMode.BOOK -> Symbols.Book
                    ReadingMode.PAPER -> Symbols.Paper
                    ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 52.dp)
                        .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(mode) }
                        .semantics { this.selected = active }
                        .padding(horizontal = 6.dp, vertical = 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, Modifier.size(17.dp), tint = if (active) Ink.Accent else Ink.Muted)
                    Spacer(Modifier.height(5.dp))
                    Text(
                        mode.localizedLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Ink.Accent else Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (idx < modes.lastIndex) {
                    VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                }
            }
        }
    } else {
        val rows = remember(modes) { modes.chunked(2) }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(0.5.dp, Ink.Line.copy(alpha = 0.65f), shape),
        ) {
            rows.forEachIndexed { rowIdx, pair ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    pair.forEachIndexed { colIdx, mode ->
                        val active = mode == selected
                        val icon = when (mode) {
                            ReadingMode.CONTINUOUS -> Symbols.Continuous
                            ReadingMode.BOOK -> Symbols.Book
                            ReadingMode.PAPER -> Symbols.Paper
                            ReadingMode.DOUBLE_PAGE -> Symbols.DoublePage
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 48.dp)
                                .background(if (active) Ink.Accent.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable(role = Role.Tab) { onSelect(mode) }
                                .semantics { this.selected = active }
                                .padding(horizontal = 10.dp, vertical = 11.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, Modifier.size(17.dp), tint = if (active) Ink.Accent else Ink.Muted)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                mode.localizedLabel(),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) Ink.Accent else Ink.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (colIdx < pair.lastIndex) {
                            VerticalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                        }
                    }
                }
                if (rowIdx < rows.lastIndex) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                }
            }
        }
    }
}

fun statusFilterLabel(value: String): String = when (value) {
    "finished" -> tr("Finished", "Terminados")
    "reading" -> tr("Reading", "Leyendo")
    "unread" -> tr("Unread", "Sin leer")
    else -> value
}

@Composable
fun FilterSheet(
    vm: LibraryViewModel,
    ui: LibraryUi,
    dismiss: () -> Unit,
) {
    val hasShelves = ui.shelves.isNotEmpty()
    var facet by rememberSaveable(hasShelves) { mutableStateOf(if (hasShelves) "shelf" else "author") }
    if (!hasShelves && facet == "shelf") facet = "author"
    val queryState = rememberTextFieldState()
    val searchText = queryState.text.toString()
    val books = ui.allBooks
    val currentQuery = ui.query

    val facetEntries = remember(books, ui.shelves, ui.shelfBookIds, facet, searchText) {
        val needle = normalizeSearch(searchText)
        if (facet == "shelf") {
            val availableIds = books.filter { it.book.available }.mapTo(HashSet()) { it.book.id }
            ui.shelves
                .filter { normalizeSearch(it.name).contains(needle) }
                .map { shelf ->
                    val count = ui.shelfBookIds[shelf.id]?.count { it in availableIds } ?: 0
                    Triple(shelf.id, shelf.name, count)
                }
        } else {
            val counts = LinkedHashMap<String, Int>()
            for (item in books) {
                when (facet) {
                    "author" -> item.book.authors.filter { it.isNotBlank() }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                    "tag" -> item.book.tags.filter { it.isNotBlank() }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                    "series" -> item.book.series.takeIf { it.isNotBlank() }?.let { counts[it] = (counts[it] ?: 0) + 1 }
                }
            }
            counts.entries
                .filter { normalizeSearch(it.key).contains(needle) }
                .sortedBy { normalizeSearch(it.key) }
                .map { Triple(it.key, it.key, it.value) }
        }
    }

    ReaderSheet(dismiss) {
        Text(t("Display, sort & filter", "Vista, orden y filtros"), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text(t("Layout", "Diseño"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 10.dp))
            SegmentedRowPicker(
                options = listOf(0, 2, 3, 4),
                selected = ui.gridColumns,
                labelOf = { cols -> if (cols == 0) t("List", "Lista") else "$cols col" },
                onSelect = vm::setBookGridColumns,
            )

            ReaderSettingsSwitchRow(
                title = t("Group by series", "Agrupar por serie"),
                subtitle = t("Organize library books under series headers", "Organiza los libros de la biblioteca bajo cabeceras de serie"),
                checked = currentQuery.groupBySeries,
                onCheckedChange = vm::setBookGroupBySeries,
            )

            Text(t("Sort by", "Ordenar por"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
            BookSort.entries.forEach { sort ->
                val active = currentQuery.sort == sort
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (active) vm.setBookSort(sort, !currentQuery.ascending)
                            else {
                                val defaultAsc = sort != BookSort.LAST_READ && sort != BookSort.RECENTLY_ADDED
                                vm.setBookSort(sort, defaultAsc)
                            }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(sort.localizedLabel(), Modifier.weight(1f), color = if (active) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium)
                    if (active) {
                        Text(if (currentQuery.ascending) "Asc" else "Desc", color = Ink.Accent, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(end = 6.dp))
                        Icon(if (currentQuery.ascending) Symbols.Up else Symbols.Down, null, Modifier.size(16.dp), tint = Ink.Accent)
                    }
                }
            }

            Text(t("Status", "Estado"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
            SegmentedRowPicker(
                options = BookStatusFilter.entries,
                selected = currentQuery.effectiveStatus,
                labelOf = { it.localizedLabel() },
                onSelect = vm::setStatusFilter,
            )
            Spacer(Modifier.height(6.dp))
            ReaderSettingsSwitchRow(
                title = t("Downloaded only", "Solo descargados"),
                subtitle = t("Show only books saved on this device", "Muestra solo libros guardados en este dispositivo"),
                checked = currentQuery.downloadedOnly,
                onCheckedChange = vm::setDownloadedOnly,
            )
            ReaderSettingsSwitchRow(
                title = t("PDF & EPUB only", "Solo PDF y EPUB"),
                subtitle = t("Hide formats that cannot be opened here", "Oculta formatos que no se pueden abrir aquí"),
                checked = currentQuery.hideNonPdf,
                onCheckedChange = vm::setBookHideNonPdf,
            )

            Text(t("By facet", "Por categoría"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            val facetTabs = buildList {
                if (hasShelves) {
                    add(EditorialTab("shelf", if (ui.selectedShelfId != null) t("Shelves •", "Estanterías •") else t("Shelves", "Estanterías")))
                }
                add(EditorialTab("author", if (currentQuery.effectiveAuthor.isNotBlank()) t("Authors •", "Autores •") else t("Authors", "Autores")))
                add(EditorialTab("series", if (currentQuery.effectiveSeries.isNotBlank()) t("Series •", "Series •") else t("Series", "Series")))
                add(EditorialTab("tag", if (currentQuery.effectiveTag.isNotBlank()) t("Tags •", "Etiquetas •") else t("Tags", "Etiquetas")))
            }
            if (hasShelves) {
                EditorialScrollableTabBar(
                    tabs = facetTabs,
                    selectedKey = facet,
                    onSelect = { facet = it; queryState.clearText() },
                )
            } else {
                EditorialEqualTabBar(
                    tabs = facetTabs,
                    selectedKey = facet,
                    onSelect = { facet = it; queryState.clearText() },
                )
            }
            Spacer(Modifier.height(10.dp))
            SearchField(
                state = queryState,
                placeholder = when (facet) {
                    "shelf" -> t("Find a shelf", "Buscar una estantería")
                    "author" -> t("Find an author", "Buscar un autor")
                    "series" -> t("Find a series", "Buscar una serie")
                    else -> t("Find a tag", "Buscar una etiqueta")
                },
                containerColor = Ink.Raised.copy(alpha = .65f),
            )
            Spacer(Modifier.height(8.dp))
            val selectedFacetValue = when (facet) {
                "shelf" -> ui.selectedShelfId.orEmpty()
                "author" -> currentQuery.effectiveAuthor
                "series" -> currentQuery.effectiveSeries
                else -> currentQuery.effectiveTag
            }
            Surface(
                color = Ink.Raised.copy(alpha = .4f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .5f)),
            ) {
                if (facetEntries.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth().height(200.dp).padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            when (facet) {
                                "shelf" -> t("No matching shelves", "No hay estanterías que coincidan")
                                "author" -> t("No matching authors", "No hay autores que coincidan")
                                "series" -> t("No series found in this library", "No hay series en esta biblioteca")
                                else -> t("No matching tags", "No hay etiquetas que coincidan")
                            },
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().height(200.dp)) {
                        items(facetEntries, key = { "$facet:${it.first}" }) { (key, label, count) ->
                            val isSelected = selectedFacetValue.equals(key, ignoreCase = facet != "shelf")
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (facet == "shelf") {
                                            vm.selectShelf(if (isSelected) null else key)
                                        } else {
                                            val next = if (isSelected) "" else key
                                            when (facet) {
                                                "author" -> vm.setAuthorFilter(next)
                                                "series" -> vm.setSeriesFilter(next)
                                                else -> vm.setTagFilter(next)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(label, Modifier.weight(1f), color = if (isSelected) Ink.Accent else Ink.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(count.toString(), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 8.dp))
                                if (isSelected) Icon(Symbols.Check, t("Selected", "Seleccionado"), Modifier.size(17.dp), tint = Ink.Accent)
                            }
                        }
                    }
                }
            }

            if (currentQuery.hasActiveFilters || ui.selectedShelfId != null) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Ink.Line)
                TextButton({ vm.clearFilters(includeShelf = true) }) { Text(t("Reset all filters", "Restablecer todos los filtros"), color = Ink.Error) }
            }
        }
    }
}

@Composable
fun DownloadSheet(item: LibraryBook, vm: LibraryViewModel, dismiss: () -> Unit) {
    val download = item.download
    val active = download != null && download.active
    ReaderSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 28.dp).padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BookCover(item.book, LocalContext.current, Modifier.width(90.dp).height(135.dp))
            Spacer(Modifier.height(20.dp))
            Text(item.book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Text(when {
                download == null -> t("Download not active.", "Descarga inactiva.")
                download.state == DownloadEntity.FAILED -> download.error ?: t("Download interrupted. Try again.", "Descarga interrumpida. Inténtalo de nuevo.")
                download.state == DownloadEntity.READY -> t("Available offline", "Disponible sin conexión")
                download.state == DownloadEntity.QUEUED -> if (download.error == null) t("Preparing download…", "Preparando descarga…") else t("Waiting to retry…", "Esperando para reintentar…")
                else -> t("Saving for offline reading…", "Guardando para lectura sin conexión…")
            }, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(22.dp))
            if (active) {
                val dl = download!!
                if (dl.total > 0) {
                    LinearProgressIndicator(progress = { (dl.bytes.toFloat() / dl.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Line, drawStopIndicator = {})
                    val summary = if (dl.bytes <= dl.total) t("${formatBytes(dl.bytes)} of ${formatBytes(dl.total)}", "${formatBytes(dl.bytes)} de ${formatBytes(dl.total)}") else formatBytes(dl.bytes)
                    Text(summary, Modifier.padding(top = 10.dp), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                } else LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Line)
                TextButton({ vm.cancelDownload(item.book.id) }, Modifier.padding(top = 14.dp)) { Text(t("Cancel download", "Cancelar descarga")) }
            } else if (download == null || download.state == DownloadEntity.FAILED) {
                Button({ vm.download(item) }, shape = RoundedCornerShape(14.dp)) { Text(if (download == null) t("Download PDF", "Descargar PDF") else t("Try again", "Reintentar")) }
            } else TextButton(dismiss) { Text(t("Done", "Hecho")) }
        }
    }
}

@Composable
private fun SecondarySheetButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(14.dp),
        color = Ink.Raised.copy(alpha = .72f),
        contentColor = Ink.Text,
        border = BorderStroke(.5.dp, Ink.Line.copy(alpha = .65f)),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = Ink.Accent)
            Spacer(Modifier.width(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ActionRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, subtitle: String? = null, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = action).padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp), tint = Ink.Accent)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable internal fun SectionLabel(text: String, topPadding: androidx.compose.ui.unit.Dp = 28.dp) {
    Text(text, Modifier.padding(top = topPadding, bottom = 14.dp), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
}
fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
    bytes > 0 -> "${(bytes / 1024).coerceAtLeast(1)} KB"
    else -> "0 KB"
}
