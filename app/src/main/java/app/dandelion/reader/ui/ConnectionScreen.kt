package app.dandelion.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.R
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
    onOpenLocalPdf: (() -> Unit)? = null,
    onAddLocalFolder: (() -> Unit)? = null,
    onConnectShelfmark: (() -> Unit)? = null,
    onSwitchToManga: (() -> Unit)? = null,
    mangaLocalMode: Boolean = true,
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
    Box(Modifier.fillMaxSize().background(Ink.Background).safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxHeight().widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            if (canGoBack) IconButton(onBack, Modifier.padding(top = 4.dp).offset(x = (-12).dp)) { Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text) }
            else Spacer(Modifier.height(42.dp))
            Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(72.dp))
            Spacer(Modifier.height(14.dp))
            Text("Dandelion Reader", style = MaterialTheme.typography.displaySmall, color = Ink.Text)
            Spacer(Modifier.height(12.dp))
            Text(
                if (existing == null && isAdding) t("Add another library.", "Añade otra biblioteca.") else t("Your books. A little closer.", "Tus libros, un poco más cerca."),
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.Muted,
            )
            Spacer(Modifier.height(42.dp))
            Text("CALIBRE-WEB", style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
            Spacer(Modifier.height(16.dp))

            routes.forEachIndexed { index, draft ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                ConnectionField(
                    value = draft.address,
                    change = { updated ->
                        routes = routes.toMutableList().also { list -> list[index] = list[index].copy(address = updated) }
                    },
                    label = if (index == 0) t("Server URL", "URL del servidor") else t("Backup route ${index + 1} URL", "URL de ruta alternativa ${index + 1}"),
                    type = KeyboardType.Uri,
                    action = ImeAction.Next,
                    enabled = !busy,
                    trailing = if (index > 0) {
                        {
                            IconButton(
                                onClick = { routes = routes.filterIndexed { i, _ -> i != index } },
                                enabled = !busy,
                            ) { Icon(Symbols.Close, t("Remove route", "Quitar ruta"), Modifier.size(18.dp), tint = Ink.Muted) }
                        }
                    } else null,
                )
                if (looksLikeBareLanAddress(draft.address)) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            t("No scheme defaults to HTTPS. Using local HTTP?", "Sin protocolo se usa HTTPS. ¿Usas HTTP local?"),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                        )
                        TextButton(
                            onClick = {
                                routes = routes.toMutableList().also { list ->
                                    list[index] = list[index].copy(address = "http://${draft.address.trim()}")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(t("Use http://", "Usar http://"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                        }
                    }
                }
                if (draft.address.trim().startsWith("http://", true)) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(
                            value = draft.allowHttp,
                            enabled = !busy,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                routes = routes.toMutableList().also { list -> list[index] = list[index].copy(allowHttp = checked) }
                            },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(draft.allowHttp, onCheckedChange = null, enabled = !busy, modifier = Modifier.padding(12.dp))
                        Column {
                            Text(t("Trust this HTTP server", "Confiar en este servidor HTTP"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                            Text(t("Credentials travel without encryption.", "Las credenciales viajan sin cifrar."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                        }
                    }
                }
            }

            if (routes.size < 5) {
                TextButton(
                    onClick = { routes = routes + RouteDraft("", false) },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(Symbols.Add, null, Modifier.size(16.dp), tint = Ink.Accent)
                    Spacer(Modifier.width(6.dp))
                    Text(t("Add backup route (LAN, Tailscale…)", "Añadir ruta alternativa (LAN, Tailscale…)"), style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                }
            }

            Spacer(Modifier.height(12.dp))
            ConnectionField(name, { name = it }, t("Server name (optional)", "Nombre del servidor (opcional)"), KeyboardType.Text, ImeAction.Next, enabled = !busy)
            Spacer(Modifier.height(12.dp))
            ConnectionField(username, { username = it }, t("Username (optional for open OPDS)", "Usuario (opcional en OPDS abierto)"), KeyboardType.Text, ImeAction.Next, enabled = !busy)
            Spacer(Modifier.height(12.dp))
            ConnectionField(password, { password = it }, t("Password", "Contraseña"), KeyboardType.Password, ImeAction.Done, true, !busy, submit)
            if (error != null) Text(error, Modifier.padding(top = 16.dp), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
            if (testResult != null && error == null) {
                Text(testResult, Modifier.padding(top = 14.dp), color = Ink.Accent, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(24.dp))
            Button(
                submit,
                enabled = !busy && hasValidRoute,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.OnAccent)
                else {
                    Text(when {
                        existing != null -> t("Save connection", "Guardar conexión")
                        isAdding -> t("Add server", "Añadir servidor")
                        else -> t("Connect to library", "Conectar a la biblioteca")
                    })
                    Spacer(Modifier.width(10.dp)); Icon(Symbols.Forward, null, Modifier.size(18.dp))
                }
            }
            if (onTestConnection != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        focus.clearFocus()
                        onTestConnection(sanitizedRoutes(), username, password)
                    },
                    enabled = !busy && hasValidRoute,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Text),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(t("Test connection", "Probar conexión"), style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(t("Stored securely on this device.", "Guardado de forma segura en este dispositivo."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
            }
            if (existing == null && !isAdding && onOpenLocalPdf != null) {
                Spacer(Modifier.height(20.dp))
                OutlinedButton(
                    onClick = onOpenLocalPdf,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                ) {
                    Icon(Symbols.File, null, Modifier.size(18.dp), tint = Ink.Accent)
                    Spacer(Modifier.width(10.dp))
                    Text(t("Open a local PDF", "Abrir un PDF local"), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (existing == null && !isAdding && onAddLocalFolder != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onAddLocalFolder,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                ) {
                    Icon(Symbols.FolderAdd, null, Modifier.size(18.dp), tint = Ink.Accent)
                    Spacer(Modifier.width(10.dp))
                    Text(t("Add a local folder", "Añadir una carpeta local"), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (existing == null && !isAdding && onConnectShelfmark != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onConnectShelfmark,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Text),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                ) {
                    Icon(Symbols.Browse, null, Modifier.size(18.dp), tint = Ink.Accent)
                    Spacer(Modifier.width(10.dp))
                    Text(t("Connect Shelfmark (Browse Books)", "Conectar Shelfmark (Explorar libros)"), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (existing == null && !isAdding && onSwitchToManga != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onSwitchToManga,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Text),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                ) {
                    MangaModeIcon(localMode = mangaLocalMode, tint = Ink.Accent, size = 18.dp, badgeRingColor = Ink.Background)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (mangaLocalMode) t("Open Manga (Local mode)", "Abrir Manga (Modo local)")
                        else t("Connect Suwayomi (Manga)", "Conectar Suwayomi (Manga)"),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            if (onRemove != null) {
                Spacer(Modifier.height(16.dp))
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

@Composable
private fun ConnectionField(
    value: String,
    change: (String) -> Unit,
    label: String,
    type: KeyboardType,
    action: ImeAction,
    password: Boolean = false,
    enabled: Boolean = true,
    submit: () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, shape = RoundedCornerShape(14.dp),
        trailingIcon = trailing,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Ink.Surface, focusedContainerColor = Ink.Surface,
            unfocusedBorderColor = Ink.Line, focusedBorderColor = Ink.Accent, unfocusedLabelColor = Ink.Muted,
        ),
    )
}
