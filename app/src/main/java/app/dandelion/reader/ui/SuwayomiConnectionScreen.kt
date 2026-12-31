package app.dandelion.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.dandelion.reader.i18n.localizedHelper
import app.dandelion.reader.i18n.localizedLabel
import app.dandelion.reader.i18n.t
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection

@Composable
fun SuwayomiConnectionScreen(
    existing: SuwayomiConnection?,
    canGoBack: Boolean,
    isAdding: Boolean = false,
    busy: Boolean,
    error: String?,
    testResult: String? = null,
    onBack: () -> Unit,
    onSwitchToBooks: (() -> Unit)? = null,
    onUseLocalMode: (() -> Unit)? = null,
    onConnect: (
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
        name: String,
    ) -> Unit,
    onTestConnection: ((
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
    ) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val initialRoutes = remember(existing?.id) {
        existing?.allRoutes?.map { RouteDraft(it.endpoint, it.allowHttp) } ?: listOf(RouteDraft("", false))
    }
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var routes by rememberSaveable(existing?.id, stateSaver = RouteDraftListSaver) { mutableStateOf(initialRoutes) }
    var authMode by rememberSaveable(existing?.id) { mutableStateOf(existing?.authMode ?: SuwayomiAuthMode.NONE) }
    var username by rememberSaveable(existing?.id) { mutableStateOf(existing?.username.orEmpty()) }
    // Secrets deliberately never enter SavedStateHandle or saved Bundles.
    var password by remember(existing?.id) { mutableStateOf(existing?.password.orEmpty()) }
    var bearerToken by remember(existing?.id) {
        mutableStateOf(if (existing?.authMode == SuwayomiAuthMode.BEARER) existing.bearerToken else "")
    }
    var confirmRemove by remember { mutableStateOf(false) }

    val focus = LocalFocusManager.current
    val hasValidRoute = routes.any { it.address.isNotBlank() }
    val credentialsValid = when (authMode) {
        SuwayomiAuthMode.NONE -> true
        SuwayomiAuthMode.BASIC, SuwayomiAuthMode.SIMPLE_LOGIN, SuwayomiAuthMode.COOKIE_LOGIN ->
            username.isNotBlank() && password.isNotBlank()
        SuwayomiAuthMode.BEARER -> bearerToken.isNotBlank()
    }
    val sanitizedRoutes = {
        routes.filter { it.address.isNotBlank() }.map { draft ->
            RouteDraft(draft.address, draft.allowHttp && draft.address.trim().startsWith("http://", true))
        }
    }
    val submit = {
        if (!busy && hasValidRoute && credentialsValid) {
            focus.clearFocus()
            onConnect(sanitizedRoutes(), authMode, username, password, bearerToken, name)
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
                eyebrow = t("MANGA SERVER", "SERVIDOR DE MANGA"),
                title = "Suwayomi-Server",
                subtitle = if (existing != null) {
                    t("Update your Suwayomi-Server routes and login.", "Actualiza las rutas y credenciales de tu Suwayomi-Server.")
                } else {
                    t("Connect your self-hosted Suwayomi-Server.", "Conecta tu servidor propio de Suwayomi-Server.")
                },
                canGoBack = canGoBack,
                onBack = onBack,
                trailingActions = {
                    if (onUseLocalMode != null) {
                        TextButton(onUseLocalMode) {
                            MangaModeIcon(localMode = true, tint = Ink.Accent, size = 16.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(t("Local mode", "Modo local"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (onSwitchToBooks != null && existing == null) {
                        TextButton(onSwitchToBooks) {
                            Icon(Symbols.Book, null, Modifier.size(16.dp), tint = Ink.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(t("Books mode", "Modo libros"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
            )

            EditorialRouteFields(
                routes = routes,
                onRoutesChange = { routes = it },
                urlPlaceholder = "https://manga.example.com",
                httpWarningSubtitle = t("Traffic on this route is not TLS-encrypted.", "El tráfico de esta ruta no está cifrado con TLS."),
                enabled = !busy,
            )

            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = name,
                onValueChange = { name = it },
                label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                placeholder = t("Home Suwayomi", "Suwayomi de casa"),
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
                enabled = !busy,
            )

            Spacer(Modifier.height(22.dp))
            Text(t("Authentication", "Autenticación"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Ink.Raised, RoundedCornerShape(10.dp))
                    .padding(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                SuwayomiAuthMode.entries.chunked(3).forEach { rowModes ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        rowModes.forEach { mode ->
                            val active = authMode == mode
                            Surface(
                                onClick = { if (!busy) authMode = mode },
                                modifier = Modifier.weight(1f).heightIn(min = 38.dp),
                                shape = RoundedCornerShape(7.dp),
                                color = if (active) Ink.Accent.copy(alpha = .15f) else Ink.Raised,
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                                    Text(
                                        mode.localizedLabel().substringBefore(" ("),
                                        color = if (active) Ink.Accent else Ink.Muted,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Text(
                authMode.localizedHelper(),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                modifier = Modifier.padding(top = 6.dp),
            )

            if (authMode == SuwayomiAuthMode.BASIC || authMode == SuwayomiAuthMode.SIMPLE_LOGIN || authMode == SuwayomiAuthMode.COOKIE_LOGIN) {
                Spacer(Modifier.height(18.dp))
                EditorialFormField(
                    value = username,
                    onValueChange = { username = it },
                    label = t("Username", "Usuario"),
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
            } else if (authMode == SuwayomiAuthMode.BEARER) {
                Spacer(Modifier.height(18.dp))
                EditorialFormField(
                    value = bearerToken,
                    onValueChange = { bearerToken = it },
                    label = t("Bearer access token", "Token de acceso Bearer"),
                    placeholder = t("Paste access token", "Pega el token de acceso"),
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    password = true,
                    enabled = !busy,
                    onSubmit = submit,
                )
            }

            if (error != null) {
                Text(error, Modifier.padding(top = 16.dp), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
            }
            if (testResult != null && error == null) {
                Text(testResult, Modifier.padding(top = 16.dp), color = Ink.Accent, style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(28.dp))
            EditorialConnectionActions(
                primaryLabel = when {
                    existing != null -> t("Save Suwayomi server", "Guardar servidor Suwayomi")
                    isAdding -> t("Add Suwayomi server", "Añadir servidor Suwayomi")
                    else -> t("Connect Suwayomi", "Conectar Suwayomi")
                },
                enabled = hasValidRoute && credentialsValid,
                busy = busy,
                onPrimary = submit,
                onTestConnection = onTestConnection?.let { test ->
                    {
                        if (!busy && hasValidRoute && credentialsValid) {
                            focus.clearFocus()
                            test(sanitizedRoutes(), authMode, username, password, bearerToken)
                        }
                    }
                },
            )

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(
                    t("Credentials and tokens stay encrypted in Android Keystore.", "Las credenciales y los tokens permanecen cifrados en Android Keystore."),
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
                    Text(t("Remove Suwayomi server", "Eliminar servidor Suwayomi"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }

    if (confirmRemove && onRemove != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(t("Remove Suwayomi server?", "¿Eliminar el servidor Suwayomi?")) },
            text = {
                Text(
                    t(
                        "Cached covers, offline chapter downloads, and queued updates for this server will be removed from this device.",
                        "Se eliminarán de este dispositivo las portadas en caché, los capítulos descargados sin conexión y las actualizaciones en cola de este servidor.",
                    ),
                )
            },
            confirmButton = { TextButton({ confirmRemove = false; onRemove() }) { Text(t("Remove", "Eliminar"), color = Ink.Error) } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}
