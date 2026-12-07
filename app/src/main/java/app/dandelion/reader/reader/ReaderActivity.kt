package app.dandelion.reader.reader

import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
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
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.ui.*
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
    val lifecycle = LocalLifecycleOwner.current
    var controls by rememberSaveable { mutableStateOf(false) }
    var showModes by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
    var slider by remember { mutableStateOf<Float?>(null) }
    val reference = remember { ViewReference() }
    val modeOpacity = remember { Animatable(1f) }
    LaunchedEffect(controls) { if (!controls) slider = null }
    LaunchedEffect(mode) {
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) { modeOpacity.snapTo(.5f); modeOpacity.animateTo(1f, tween(140)) }
        else modeOpacity.snapTo(1f)
    }
    val nativeView = LocalView.current
    val bars = remember(activity, nativeView) { WindowCompat.getInsetsController(activity.window, nativeView) }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) { reference.view?.savePosition(); vm.persist() }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { reference.view?.savePosition(); vm.persist(); lifecycle.lifecycle.removeObserver(observer) }
    }
    SideEffect {
        val visible = controls || error != null
        if (reference.barsVisible != visible) {
            reference.barsVisible = visible
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsetsCompat.Type.systemBars()) else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(activity) { onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) } }

    Box(Modifier.fillMaxSize().background(Ink.Background)) {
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
                    factory = { context -> PdfReaderView(context).also { view ->
                        reference.view = view
                        view.onTap = { controls = !controls }
                        view.onPosition = vm::position
                        view.bind(loaded.engine, ReadingAnchor(progress.page, progress.offset), mode)
                    } },
                    update = { view ->
                        view.keepScreenOn = preferences.keepAwake
                        view.bind(loaded.engine, ReadingAnchor(progress.page, progress.offset), mode)
                        view.setReadingMode(mode)
                    },
                    onRelease = { view -> view.savePosition(); view.onPosition = null; view.onTap = null; if (reference.view === view) reference.view = null },
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = modeOpacity.value }.windowInsetsPadding(WindowInsets.displayCutout),
                )
            }
        }
        AnimatedVisibility(visible = controls && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.TopCenter)) {
            Surface(color = Ink.Background.copy(alpha = .95f)) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 18.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ reference.view?.savePosition(); activity.finish() }) { Icon(Symbols.Back, "Back to library", tint = Ink.Text) }
                    Text(document?.book?.title.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        AnimatedVisibility(visible = controls && document != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(130)), modifier = Modifier.align(Alignment.BottomCenter)) {
            Surface(color = Ink.Background.copy(alpha = .95f), shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ showJump = true }) { Text("${(slider?.roundToInt() ?: progress.page) + 1} / ${progress.pageCount}", color = Ink.Text, style = MaterialTheme.typography.labelLarge) }
                        Spacer(Modifier.weight(1f))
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
