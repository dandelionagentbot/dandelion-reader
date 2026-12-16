package app.dandelion.reader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dandelion.reader.reader.ReaderActivity
import app.dandelion.reader.ui.*
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val incomingPdfUri = MutableStateFlow<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        handlePdfIntent(intent)
        setContent { DandelionTheme { DandelionApp(incomingPdfUri = incomingPdfUri) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePdfIntent(intent)
    }

    private fun handlePdfIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri != null) {
            incomingPdfUri.value = uri
            intent?.data = null
            intent?.removeExtra(Intent.EXTRA_STREAM)
        }
    }
}

@Composable
fun DandelionApp(
    vm: LibraryViewModel = viewModel(),
    incomingPdfUri: MutableStateFlow<Uri?> = remember { MutableStateFlow(null) },
) {
    val ready by vm.initialized.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val hasLocalBooks by vm.hasLocalBooks.collectAsStateWithLifecycle()
    val editing by vm.editingConnection.collectAsStateWithLifecycle()
    val adding by vm.addingServer.collectAsStateWithLifecycle()
    val connecting by vm.connectionBusy.collectAsStateWithLifecycle()
    val error by vm.connectionError.collectAsStateWithLifecycle()
    val open by vm.openReader.collectAsStateWithLifecycle()
    val download by vm.downloadFocus.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val history by vm.readingHistory.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val pendingExternalUri by incomingPdfUri.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val openLocalPdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLocalPdf(uri)
    }
    val openLocalPdf = { openLocalPdfLauncher.launch(arrayOf("application/pdf")) }

    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.onResume() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(ready, pendingExternalUri) {
        if (ready && pendingExternalUri != null) {
            val uri = pendingExternalUri!!
            incomingPdfUri.value = null
            vm.importLocalPdf(uri)
        }
    }
    LaunchedEffect(open) {
        open?.let { id -> context.startActivity(Intent(context, ReaderActivity::class.java).putExtra("bookId", id)); vm.openReader.value = null }
    }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    when {
        !ready -> Box(Modifier.fillMaxSize().background(Ink.Background), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Accent) }
        (connection == null && !hasLocalBooks) || editing || adding -> {
            val target = if (adding) null else connection
            Box(Modifier.fillMaxSize()) {
                ConnectionScreen(
                    existing = target,
                    canGoBack = connection != null || hasLocalBooks,
                    busy = connecting,
                    error = error,
                    onBack = { vm.editConnection(false); vm.addServer(false) },
                    onConnect = { routes, user, pass, name -> vm.connect(routes, user, pass, target?.id, name) },
                    onRemove = target?.let { server -> { vm.removeServer(server.id) } },
                    onOpenLocalPdf = openLocalPdf,
                )
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
            }
        }
        else -> Box(Modifier.fillMaxSize()) {
            LibraryScreen(
                vm = vm,
                onSettings = { sheet = "settings" },
                onDetails = { sheet = "book:$it" },
                onFilters = { sheet = "filters" },
                onOpenLocalPdf = openLocalPdf,
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 76.dp))
            when {
                sheet == "settings" -> SettingsSheet(
                    vm = vm,
                    stats = ui.stats,
                    history = history,
                    onOpenStats = { sheet = "stats" },
                    onOpenLocalPdf = { sheet = null; openLocalPdf() },
                    dismiss = { sheet = null },
                )
                sheet == "stats" -> ReadingStatsSheet(
                    history = history,
                    books = ui.allBooks,
                    onOpenBook = { book -> sheet = null; vm.open(book) },
                    onClearHistory = vm::clearReadingHistory,
                    dismiss = { sheet = null },
                )
                sheet == "filters" -> FilterSheet(ui.allBooks, ui.query.filterKind, ui.query.filter, vm::filter) { sheet = null }
                sheet?.startsWith("book:") == true -> ui.allBooks.firstOrNull { it.book.id == sheet?.removePrefix("book:") }?.let { BookDetailSheet(it, vm) { sheet = null } }
            }
            if (sheet == null) download?.let { id -> ui.allBooks.firstOrNull { it.book.id == id }?.let { DownloadSheet(it, vm, vm::dismissDownload) } }
        }
    }
}
