package app.dandelion.reader.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.data.*
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSheet(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val maxHeight = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * .84f).toDp() }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Ink.Surface, contentColor = Ink.Text, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Ink.Muted.copy(alpha = .5f)) }) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).navigationBarsPadding(), content = content)
    }
}

@Composable
fun BookDetailSheet(item: LibraryBook, vm: LibraryViewModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    ReaderSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCover(item.book, context, Modifier.width(88.dp).height(132.dp))
                Column(Modifier.weight(1f).padding(start = 20.dp)) {
                    Text(item.book.title, style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(item.book.author, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                    if (item.book.series.isNotBlank()) Text(item.book.series, Modifier.padding(top = 8.dp), color = Ink.Warm, style = MaterialTheme.typography.bodySmall)
                }
            }
            item.progress?.takeIf { it.started }?.let { progress ->
                Spacer(Modifier.height(24.dp))
                Row { Text(if (progress.finished) "Finished" else "Page ${progress.page + 1} of ${progress.pageCount}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall); Spacer(Modifier.weight(1f)); Text("${(progress.fraction * 100).roundToInt()}%", color = Ink.Accent, style = MaterialTheme.typography.bodySmall) }
                LinearProgressIndicator(progress = { progress.fraction }, Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp), color = Ink.Accent, trackColor = Ink.Line, drawStopIndicator = {})
            }
            Spacer(Modifier.height(24.dp))
            val local = item.download?.state == DownloadEntity.READY
            if (item.book.pdfUrl != null || local) {
                Button({ dismiss(); vm.open(item) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp)) {
                    Text(if (item.progress?.started == true && !item.progress.finished) "Resume reading" else "Read PDF")
                    Spacer(Modifier.width(10.dp)); Icon(Symbols.Forward, null, Modifier.size(18.dp))
                }
                if (local) ActionRow("Remove download", Symbols.Delete, "Keeps your reading progress") { vm.removeDownload(item.book.id); dismiss() }
                else if (item.download?.active == true) ActionRow("Cancel download", Symbols.Close) { vm.cancelDownload(item.book.id); dismiss() }
                else ActionRow("Download PDF", Symbols.Download, item.book.pdfBytes.takeIf { it > 0 }?.let(::formatBytes)) { dismiss(); vm.download(item) }
            } else Text("PDF unavailable", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            if (!local && item.download?.path != null) ActionRow("Remove local copy", Symbols.Delete, "Keeps your reading progress") { vm.removeDownload(item.book.id); dismiss() }
            if (item.progress?.started == true) {
                ActionRow("Start again", Symbols.Restart) { dismiss(); vm.restart(item) }
                ActionRow("Mark as unread", Symbols.Unread) { vm.unread(item.book.id); dismiss() }
            }
            if (item.book.description.isNotBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 20.dp), color = Ink.Line)
                Text(item.book.description.take(24_000), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (item.book.tags.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item.book.tags.forEach { tag -> SuggestionChip(onClick = { vm.filter("tag", tag); dismiss() }, label = { Text(tag) }) }
                }
            }
        }
    }
}

@Composable
fun SettingsSheet(vm: LibraryViewModel, dismiss: () -> Unit) {
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    ReaderSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 26.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            SectionLabel("Reading")
            Text("Default reading mode", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            ModePicker(preferences.mode, vm::mode)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp).toggleable(value = preferences.keepAwake, role = Role.Switch, onValueChange = vm::keepAwake).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Keep screen awake", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(preferences.keepAwake, onCheckedChange = null)
            }
            SectionLabel("Library")
            Text(connection?.endpoint.orEmpty(), color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
            Text(connection?.username.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            ActionRow("Edit connection", Symbols.Server) { dismiss(); vm.editConnection(true) }
            ActionRow("Refresh library", Symbols.Refresh) { vm.repository.refresh(); dismiss() }
            ActionRow("Manage downloads", Symbols.Download) { vm.destination(Destination.DOWNLOADED); dismiss() }
            SectionLabel("About")
            Text("Dandelion Reader", style = MaterialTheme.typography.bodyMedium)
            Text("Version ${BuildConfig.VERSION_NAME}", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun ModePicker(selected: ReadingMode, onSelect: (ReadingMode) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Ink.Raised, RoundedCornerShape(12.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ReadingMode.entries.forEach { mode ->
            Surface(onClick = { onSelect(mode) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = mode == selected }, shape = RoundedCornerShape(9.dp), color = if (mode == selected) Ink.Accent.copy(alpha = .15f) else Ink.Raised) {
                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (mode == ReadingMode.CONTINUOUS) Symbols.Continuous else Symbols.Book, null, Modifier.size(17.dp), tint = if (mode == selected) Ink.Accent else Ink.Muted)
                    Spacer(Modifier.width(7.dp))
                    Text(if (mode == ReadingMode.CONTINUOUS) "Continuous" else "Book-style", style = MaterialTheme.typography.labelMedium, color = if (mode == selected) Ink.Accent else Ink.Muted)
                }
            }
        }
    }
}

@Composable
fun FilterSheet(books: List<LibraryBook>, kind: String, selected: String, onSelect: (String, String) -> Unit, dismiss: () -> Unit) {
    var category by rememberSaveable { mutableStateOf(kind.ifBlank { "author" }) }
    var query by rememberSaveable { mutableStateOf("") }
    val values = remember(books, category, query) {
        val needle = normalizeSearch(query)
        books.flatMap { if (category == "author") it.book.authors else it.book.tags }.distinct()
            .filter { normalizeSearch(it).contains(needle) }.sortedBy(::normalizeSearch)
    }
    ReaderSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Browse your library", style = MaterialTheme.typography.headlineMedium)
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(category == "author", { category = "author"; query = "" }, label = { Text("Authors") })
                FilterChip(category == "tag", { category = "tag"; query = "" }, label = { Text("Tags") })
            }
            SearchField(query, { query = it }, if (category == "author") "Find an author" else "Find a tag")
            LazyColumn(Modifier.heightIn(max = 380.dp).padding(top = 12.dp)) {
                item(key = "all", contentType = "choice") { ActionRow("All books", Symbols.All) { onSelect("", ""); dismiss() } }
                items(values, key = { "$category:$it" }, contentType = { "choice" }) { value ->
                    Row(Modifier.fillMaxWidth().clickable { onSelect(category, value); dismiss() }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (category == kind && value == selected) Icon(Symbols.Check, "Selected", Modifier.size(18.dp), tint = Ink.Accent)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun DownloadSheet(item: LibraryBook, vm: LibraryViewModel, dismiss: () -> Unit) {
    val download = item.download
    val active = download?.active != false && download?.state != DownloadEntity.READY
    ReaderSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 28.dp).padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BookCover(item.book, LocalContext.current, Modifier.width(90.dp).height(135.dp))
            Spacer(Modifier.height(20.dp))
            Text(item.book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Text(when {
                download?.state == DownloadEntity.FAILED -> download.error ?: "Download interrupted. Try again."
                download?.state == DownloadEntity.READY -> "Available offline"
                download?.state == DownloadEntity.QUEUED -> if (download.error == null) "Preparing download…" else "Waiting to retry…"
                else -> "Saving for offline reading…"
            }, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(22.dp))
            if (active) {
                if ((download?.total ?: 0) > 0) {
                    val total = download!!.total
                    LinearProgressIndicator(progress = { (download.bytes.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Line, drawStopIndicator = {})
                    val summary = if (download.bytes <= total) "${formatBytes(download.bytes)} of ${formatBytes(total)}" else formatBytes(download.bytes)
                    Text(summary, Modifier.padding(top = 10.dp), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                } else LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Line)
                TextButton({ vm.cancelDownload(item.book.id) }, Modifier.padding(top = 14.dp)) { Text("Cancel download") }
            } else if (download?.state == DownloadEntity.FAILED) Button({ vm.download(item) }, shape = RoundedCornerShape(14.dp)) { Text("Try again") }
            else TextButton(dismiss) { Text("Done") }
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

@Composable private fun SectionLabel(text: String) { Text(text, Modifier.padding(top = 28.dp, bottom = 14.dp), color = Ink.Accent, style = MaterialTheme.typography.labelMedium) }
fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
    bytes > 0 -> "${(bytes / 1024).coerceAtLeast(1)} KB"
    else -> "0 KB"
}
