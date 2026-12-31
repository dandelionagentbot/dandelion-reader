package app.dandelion.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.dandelion.reader.i18n.t
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.RouteDraft

internal val RouteDraftListSaver = listSaver<List<RouteDraft>, String>(
    save = { list -> list.flatMap { listOf(it.address, it.allowHttp.toString()) } },
    restore = { flat ->
        flat.chunked(2).mapNotNull { pair ->
            if (pair.size == 2) RouteDraft(pair[0], pair[1].toBooleanStrictOrNull() ?: false) else null
        }.ifEmpty { listOf(RouteDraft("", false)) }
    },
)

internal fun looksLikeBareLanAddress(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.contains("://")) return false
    val hostPort = trimmed.substringBefore('/')
    val host = hostPort.substringBefore(':').lowercase()
    return host == "localhost" ||
        host.endsWith(".local") ||
        host.startsWith("192.168.") ||
        host.startsWith("10.") ||
        host.startsWith("127.") ||
        Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.").containsMatchIn(host) ||
        hostPort.contains(':')
}

@Composable
fun ConnectionScreen(
    existing: Connection?,
    canGoBack: Boolean,
    isAdding: Boolean = false,
    busy: Boolean,
    error: String?,
    testResult: String? = null,
    onBack: () -> Unit,
    onConnect: (List<RouteDraft>, String, String, String) -> Unit,
    onTestConnection: ((List<RouteDraft>, String, String) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val initialRoutes = remember(existing?.id) {
        existing?.allRoutes?.map { RouteDraft(it.endpoint, it.allowHttp) } ?: listOf(RouteDraft("", false))
    }
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var routes by rememberSaveable(existing?.id, stateSaver = RouteDraftListSaver) { mutableStateOf(initialRoutes) }
    var username by rememberSaveable(existing?.id) { mutableStateOf(existing?.username.orEmpty()) }
    // Passwords deliberately never enter SavedStateHandle or a saved Bundle.
    var password by remember(existing?.id) { mutableStateOf(existing?.password.orEmpty()) }
    var confirmRemove by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val hasValidRoute = routes.any { it.address.isNotBlank() }
    val sanitizedRoutes = {
        routes.filter { it.address.isNotBlank() }.map { draft ->
            RouteDraft(draft.address, draft.allowHttp && draft.address.trim().startsWith("http://", true))
        }
    }
    val submit = {
        if (!busy && hasValidRoute) {
            focus.clearFocus()
            onConnect(sanitizedRoutes(), username, password, name)
        }
    }
    if (canGoBack) BackHandler(onBack = onBack)

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink.Background)
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            EditorialServiceHeader(
                eyebrow = t("OPDS LIBRARY", "BIBLIOTECA OPDS"),
                title = "Calibre-Web",
                subtitle = when {
                    existing != null -> t("Update your Calibre-Web routes and login.", "Actualiza las rutas y credenciales de tu servidor Calibre-Web.")
                    isAdding -> t("Add another OPDS library to switch between.", "Añade otra biblioteca OPDS para alternar entre ellas.")
                    else -> t("Connect your self-hosted Calibre-Web OPDS library.", "Conecta tu biblioteca OPDS propia de Calibre-Web.")
                },
                canGoBack = canGoBack,
                onBack = onBack,
            )

            EditorialRouteFields(
                routes = routes,
                onRoutesChange = { routes = it },
                urlPlaceholder = "https://books.example.com",
                httpWarningSubtitle = t("Credentials travel without encryption.", "Las credenciales viajan sin cifrar."),
                enabled = !busy,
            )

            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = name,
                onValueChange = { name = it },
                label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                placeholder = t("Home Calibre", "Calibre de casa"),
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
                enabled = !busy,
            )
            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = username,
                onValueChange = { username = it },
                label = t("Username (optional for open OPDS)", "Usuario (opcional en OPDS abierto)"),
                placeholder = "reader",
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
                enabled = !busy,
            )
            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = password,
                onValueChange = { password = it },
                label = t("Password", "Contraseña"),
                placeholder = "••••••••",
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                password = true,
                enabled = !busy,
                onSubmit = submit,
            )

            if (error != null) {
                Text(error, Modifier.padding(top = 16.dp), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
            }
            if (testResult != null && error == null) {
                Text(testResult, Modifier.padding(top = 16.dp), color = Ink.Accent, style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(28.dp))
            EditorialConnectionActions(
                primaryLabel = when {
                    existing != null -> t("Save connection", "Guardar conexión")
                    isAdding -> t("Add server", "Añadir servidor")
                    else -> t("Connect to library", "Conectar a la biblioteca")
                },
                enabled = hasValidRoute,
                busy = busy,
                onPrimary = submit,
                onTestConnection = onTestConnection?.let { test ->
                    {
                        focus.clearFocus()
                        test(sanitizedRoutes(), username, password)
                    }
                },
            )

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(
                    t("Credentials stay encrypted in Android Keystore.", "Las credenciales permanecen cifradas en Android Keystore."),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                )
            }

            if (onRemove != null) {
                Spacer(Modifier.height(14.dp))
                TextButton(
                    onClick = { confirmRemove = true },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text(t("Remove server", "Eliminar servidor"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }

    if (confirmRemove && onRemove != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(t("Remove server?", "¿Eliminar el servidor?")) },
            text = { Text(t("Local downloads and reading progress for this server will be removed from this device.", "Se eliminarán de este dispositivo las descargas locales y el progreso de lectura de este servidor.")) },
            confirmButton = { TextButton({ confirmRemove = false; onRemove() }) { Text(t("Remove", "Eliminar"), color = Ink.Error) } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}
