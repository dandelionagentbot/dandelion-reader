package app.dandelion.reader.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.ui.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class ReaderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { DandelionTheme { ReaderScreen(this) } }
    }
}

private class ViewReference { var view: PdfReaderView? = null; var barsVisible: Boolean? = null }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ReaderScreen(activity: ReaderActivity, vm: ReaderViewModel = viewModel()) {
    val document by vm.document.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val pageError by vm.pageError.collectAsStateWithLifecycle()
    val toc by vm.toc.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val searchMatches by vm.searchMatches.collectAsStateWithLifecycle()
    val activeMatchIndex by vm.activeMatchIndex.collectAsStateWithLifecycle()
    val jumpMatch by vm.jumpMatch.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val returnAnchor by vm.returnAnchor.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var controls by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var showToc by rememberSaveable { mutableStateOf(false) }
    var showModes by remember { mutableStateOf(false) }
    var showThemes by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
    var pendingExternalUri by remember { mutableStateOf<String?>(null) }
    var slider by remember { mutableStateOf<Float?>(null) }
    val reference = remember { ViewReference() }
    val modeOpacity = remember { Animatable(1f) }

    BackHandler(enabled = selection != null || searchOpen) {
        if (selection != null) vm.clearSelection()
        else if (searchOpen) { searchOpen = false; vm.clearSearch() }
    }

    LaunchedEffect(controls) { if (!controls) slider = null }
    LaunchedEffect(jumpMatch) {
        jumpMatch?.let { match ->
            reference.view?.jumpToMatch(match)
            vm.jumpMatch.value = null
        }
    }
    LaunchedEffect(mode) {
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) { modeOpacity.snapTo(.5f); modeOpacity.animateTo(1f, tween(140)) }
        else modeOpacity.snapTo(1f)
    }
    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForeground()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    reference.view?.savePosition()
                    vm.onBackground()
                    vm.persist()
                }
                else -> {}
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            reference.view?.savePosition()
            vm.onBackground()
            vm.persist()
            lifecycle.lifecycle.removeObserver(observer)
        }
    }
    SideEffect {
        val visible = controls || searchOpen || error != null
        if (reference.barsVisible != visible) {
            reference.barsVisible = visible
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsetsCompat.Type.systemBars()) else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    Box(Modifier.fillMaxSize().background(Color(PageThemeFilter.backdropColor(preferences.pageTheme)))) {
        when {
            error != null -> Column(Modifier.align(Alignment.Center).safeDrawingPadding().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Unable to open PDF", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(14.dp)); Text(error.orEmpty(), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(20.dp)); TextButton({ activity.finish() }) { Text("Back to library") }
            }
            document == null -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), color = Ink.Accent, strokeWidth = 2.dp)
            else -> {
                val loaded = document!!
                AndroidView(
                    factory = { ctx -> PdfReaderView(ctx).also { view ->
                        reference.view = view
                        view.onTap = { controls = !controls }
                        view.onPosition = vm::position
                        view.onLongPressPage = { page, pt -> controls = false; vm.selectWord(page, pt) }
                        view.onDragSelection = vm::updateSelection
                        view.onSelectionCleared = vm::clearSelection
                        view.onLinkTapped = { link ->
                            when (val target = link.target) {
                                is PdfLinkTarget.InternalPage -> {
                                    vm.recordReturnPoint(view.position())
                                    view.jumpTo(target.page)
                                }
                                is PdfLinkTarget.ExternalUri -> {
                                    pendingExternalUri = target.uri
                                }
                            }
                        }
                        view.bind(loaded.engine, ReadingAnchor(progress.page, progress.offset), mode, preferences.cropMargins, preferences.pageTheme)
                    } },
                    update = { view ->
                        view.keepScreenOn = preferences.keepAwake
                        view.bind(loaded.engine, ReadingAnchor(progress.page, progress.offset), mode, preferences.cropMargins, preferences.pageTheme)
                        view.setReadingMode(mode)
                        view.setSearchResults(searchMatches, activeMatchIndex)
                        view.setSelection(selection)
                    },
                    onRelease = { view ->
                        view.savePosition()
                        view.onPosition = null; view.onTap = null
                        view.onLongPressPage = null; view.onDragSelection = null; view.onSelectionCleared = null; view.onLinkTapped = null
                        if (reference.view === view) reference.view = null
                    },
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = modeOpacity.value }.windowInsetsPadding(WindowInsets.displayCutout),
                )
            }
        }

        // Top controls bar (normal or search mode)
        AnimatedVisibility(visible = (controls || searchOpen) && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.TopCenter)) {
            Surface(color = Ink.Background.copy(alpha = .95f)) {
                if (searchOpen) {
                    ReaderSearchBar(
                        query = searchQuery,
                        searching = searching,
                        count = searchMatches.size,
                        activeIndex = activeMatchIndex,
                        onQuery = vm::search,
                        onPrevious = vm::previousMatch,
                        onNext = vm::nextMatch,
                        onClose = { searchOpen = false; vm.clearSearch() },
                    )
                } else {
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ reference.view?.savePosition(); activity.finish() }) { Icon(Symbols.Back, "Back to library", tint = Ink.Text) }
                        Text(document?.book?.title.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (toc.isNotEmpty()) {
                            IconButton({ showToc = true }) { Icon(Symbols.Toc, "Table of contents", tint = Ink.Text, modifier = Modifier.size(21.dp)) }
                        }
                        IconButton({ searchOpen = true; controls = false }) { Icon(Symbols.Search, "Search in document", tint = Ink.Text, modifier = Modifier.size(21.dp)) }
                    }
                }
            }
        }

        // Selection floating copy pill
        AnimatedVisibility(
            visible = selection != null && !searchOpen,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(100)),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 12.dp),
        ) {
            Surface(
                color = Ink.Surface.copy(alpha = .96f),
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(.5.dp, Ink.Line),
                tonalElevation = 4.dp,
            ) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        selection?.text?.let { selectedText ->
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Selected PDF text", selectedText))
                            vm.clearSelection()
                            coroutineScope.launch { snackbar.showSnackbar("Copied to clipboard") }
                        }
                    }) {
                        Icon(Symbols.Copy, null, Modifier.size(17.dp), tint = Ink.Accent)
                        Spacer(Modifier.width(7.dp))
                        Text("Copy", color = Ink.Text, style = MaterialTheme.typography.labelLarge)
                    }
                    IconButton({ vm.clearSelection() }) {
                        Icon(Symbols.Close, "Clear selection", Modifier.size(17.dp), tint = Ink.Muted)
                    }
                }
            }
        }

        // Floating jump-back pill after following an internal PDF link or TOC jump
        AnimatedVisibility(
            visible = returnAnchor != null && !controls && !searchOpen && selection == null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(100)),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
        ) {
            val prev = returnAnchor
            if (prev != null) {
                Surface(
                    color = Ink.Surface.copy(alpha = .95f),
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    tonalElevation = 4.dp,
                ) {
                    Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            reference.view?.jumpTo(prev.page)
                            vm.clearReturnPoint()
                        }) {
                            Icon(Symbols.Back, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text("Back to p. ${prev.page + 1}", color = Ink.Text, style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton({ vm.clearReturnPoint() }) {
                            Icon(Symbols.Close, "Dismiss return", Modifier.size(16.dp), tint = Ink.Muted)
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = controls && !searchOpen && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.BottomCenter)) {
            Surface(color = Ink.Background.copy(alpha = .95f), shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ showJump = true }) { Text("${(slider?.roundToInt() ?: progress.page) + 1} / ${progress.pageCount}", color = Ink.Text, style = MaterialTheme.typography.labelLarge) }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = {
                            reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            vm.toggleCropMargins()
                        }) {
                            Icon(
                                Symbols.Crop,
                                if (preferences.cropMargins) "Disable margin crop" else "Crop white margins",
                                modifier = Modifier.size(19.dp),
                                tint = if (preferences.cropMargins) Ink.Accent else Ink.Muted,
                            )
                        }
                        Box {
                            IconButton({ showThemes = true }) {
                                Icon(
                                    Symbols.Contrast,
                                    "Page appearance",
                                    modifier = Modifier.size(19.dp),
                                    tint = if (preferences.pageTheme == PageTheme.ORIGINAL) Ink.Muted else Ink.Accent,
                                )
                            }
                            DropdownMenu(showThemes, { showThemes = false }, containerColor = Ink.Raised) {
                                PageTheme.entries.forEach { choice ->
                                    DropdownMenuItem(
                                        text = { Text(choice.label) },
                                        leadingIcon = { PageThemeSwatch(choice, choice == preferences.pageTheme) },
                                        onClick = {
                                            showThemes = false
                                            reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            vm.changePageTheme(choice)
                                        },
                                        trailingIcon = { if (choice == preferences.pageTheme) Icon(Symbols.Check, "Selected") },
                                    )
                                }
                            }
                        }
                        Box {
                            TextButton({ showModes = true }) {
                                Icon(if (mode == ReadingMode.CONTINUOUS) Symbols.Continuous else Symbols.Book, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(7.dp)); Text(if (mode == ReadingMode.CONTINUOUS) "Continuous" else "Book-style", style = MaterialTheme.typography.labelMedium)
                            }
                            DropdownMenu(showModes, { showModes = false }, containerColor = Ink.Raised) {
                                ReadingMode.entries.forEach { choice ->
                                    DropdownMenuItem(text = { Text(if (choice == ReadingMode.CONTINUOUS) "Continuous" else "Book-style") },
                                        onClick = { showModes = false; reference.view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); vm.changeMode(choice, reference.view?.position()) },
                                        trailingIcon = { if (choice == mode) Icon(Symbols.Check, "Selected") })
                                }
                            }
                        }
                    }
                    Slider(value = slider ?: progress.page.toFloat(), onValueChange = { slider = it },
                        onValueChangeFinished = { slider?.let { reference.view?.jumpTo(it.roundToInt()) }; slider = null },
                        valueRange = 0f..(progress.pageCount - 1).coerceAtLeast(1).toFloat(), enabled = progress.pageCount > 1,
                        thumb = { Box(Modifier.size(12.dp).background(if (progress.pageCount > 1) Ink.Accent else Ink.Muted, CircleShape)) },
                        track = {
                            val fraction = ((slider ?: progress.page.toFloat()) / (progress.pageCount - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
                            Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line, CircleShape)) {
                                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Ink.Accent, CircleShape))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Page" })
                    if (pageError) Text("Some pages could not be rendered. Try reopening the PDF.", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
    }

    if (showToc && toc.isNotEmpty()) {
        TocSheet(entries = toc, currentPage = progress.page, onSelect = { page ->
            showToc = false
            reference.view?.position()?.let { if (it.page != page) vm.recordReturnPoint(it) }
            reference.view?.jumpTo(page)
        }, onDismiss = { showToc = false })
    }

    pendingExternalUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingExternalUri = null },
            title = { Text("Open external link?") },
            text = { Text(uri, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    pendingExternalUri = null
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
                        .onFailure { coroutineScope.launch { snackbar.showSnackbar("No app found to open this link") } }
                }) { Text("Open") }
            },
            dismissButton = { TextButton({ pendingExternalUri = null }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }

    if (showJump) {
        var page by remember { mutableStateOf((progress.page + 1).toString()) }
        val valid = page.toIntOrNull()?.let { it in 1..progress.pageCount } == true
        val jump = {
            page.toIntOrNull()?.takeIf { it in 1..progress.pageCount }?.let {
                reference.view?.jumpTo(it - 1)
                showJump = false
            }
        }
        AlertDialog(onDismissRequest = { showJump = false }, title = { Text("Go to page") },
            text = {
                OutlinedTextField(
                    value = page,
                    onValueChange = { page = it.filter(Char::isDigit).take(7) },
                    label = { Text("Page 1–${progress.pageCount}") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { jump() }),
                )
            },
            confirmButton = { TextButton({ jump() }, enabled = valid) { Text("Go") } },
            dismissButton = { TextButton({ showJump = false }) { Text("Cancel") } }, containerColor = Ink.Surface)
    }
}

@Composable
private fun ReaderSearchBar(
    query: String,
    searching: Boolean,
    count: Int,
    activeIndex: Int,
    onQuery: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 6.dp, end = 6.dp).heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Symbols.Close, "Close search", tint = Ink.Text, modifier = Modifier.size(20.dp)) }
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).focusRequester(focusRequester).padding(vertical = 12.dp).semantics { contentDescription = "Search in document" },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
            cursorBrush = SolidColor(Ink.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            decorationBox = { inner ->
                if (query.isEmpty()) Text("Search in document", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                inner()
            },
        )
        if (searching) {
            CircularProgressIndicator(Modifier.padding(horizontal = 8.dp).size(16.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
        } else if (query.isNotBlank()) {
            Text(
                if (count > 0) "${activeIndex + 1}/$count" else "0",
                color = Ink.Muted,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        IconButton(onPrevious, enabled = count > 1) {
            Icon(Symbols.Up, "Previous match", tint = if (count > 1) Ink.Text else Ink.Muted.copy(alpha = .4f), modifier = Modifier.size(20.dp))
        }
        IconButton(onNext, enabled = count > 1) {
            Icon(Symbols.Down, "Next match", tint = if (count > 1) Ink.Text else Ink.Muted.copy(alpha = .4f), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TocSheet(entries: List<TocEntry>, currentPage: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    val activeIdx = remember(entries, currentPage) { entries.indexOfLast { it.page <= currentPage } }
    ReaderSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Table of contents", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            LazyColumn(Modifier.weight(1f, fill = false).padding(bottom = 20.dp)) {
                itemsIndexed(entries, key = { idx, item -> "$idx:${item.page}:${item.title}" }, contentType = { _, _ -> "toc" }) { idx, entry ->
                    val current = idx == activeIdx
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(entry.page) }
                            .padding(start = (entry.depth.coerceIn(0, 4) * 16).dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            entry.title,
                            Modifier.weight(1f).padding(end = 16.dp),
                            color = if (current) Ink.Accent else Ink.Text,
                            style = if (entry.depth == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (entry.page + 1).toString(),
                            color = if (current) Ink.Accent else Ink.Muted,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}
