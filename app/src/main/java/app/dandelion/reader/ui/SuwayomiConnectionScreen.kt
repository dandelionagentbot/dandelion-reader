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
        Modifier.fillMaxSize().background(Ink.Background).safeDrawingPadding().imePadding(),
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
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canGoBack) {
                    IconButton(onBack, Modifier.offset(x = (-12).dp)) {
                        Icon(Symbols.Back, t("Back", "Atrás"), tint = Ink.Text)
                    }
                } else {
                    Spacer(Modifier.height(38.dp))
                }
                Spacer(Modifier.weight(1f))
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
            }
            Spacer(Modifier.height(10.dp))
            Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(64.dp))
            Spacer(Modifier.height(14.dp))
            Text(t("Manga & Manhwa", "Manga y Manhwa"), style = MaterialTheme.typography.displaySmall, color = Ink.Text)
            Spacer(Modifier.height(10.dp))
            Text(
                if (existing != null) t("Update your Suwayomi-Server routes and login.", "Actualiza las rutas y credenciales de tu Suwayomi-Server.")
                else t("Connect your self-hosted Suwayomi-Server.", "Conecta tu servidor propio de Suwayomi-Server."),
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.Muted,
            )
            Spacer(Modifier.height(34.dp))
            Text("SUWAYOMI-SERVER", style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
            Spacer(Modifier.height(14.dp))

            routes.forEachIndexed { index, draft ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                SuwayomiField(
                    value = draft.address,
                    change = { updated ->
                        routes = routes.toMutableList().also { list -> list[index] = list[index].copy(address = updated) }
                    },
                    label = if (index == 0) t("Server URL (e.g. https://manga.example.com)", "URL del servidor (p. ej. https://manga.ejemplo.com)") else t("Backup route ${index + 1} URL", "URL de ruta alternativa ${index + 1}"),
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
                    Text(
                        t(
                            "Local IP/port addresses usually use http:// (prefix http:// to allow unencrypted LAN access).",
                            "Las direcciones IP/puerto locales suelen usar http:// (añade http:// para permitir acceso local sin cifrar).",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                        modifier = Modifier.padding(top = 6.dp),
                    )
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
                            Text(t("Traffic on this route is not TLS-encrypted.", "El tráfico de esta ruta no está cifrado con TLS."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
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
            SuwayomiField(name, { name = it }, t("Server name (optional)", "Nombre del servidor (opcional)"), KeyboardType.Text, ImeAction.Next, enabled = !busy)

            Spacer(Modifier.height(18.dp))
            Text(t("Authentication", "Autenticación"), style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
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
                                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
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
                Spacer(Modifier.height(12.dp))
                SuwayomiField(username, { username = it }, t("Username", "Usuario"), KeyboardType.Text, ImeAction.Next, enabled = !busy)
                Spacer(Modifier.height(12.dp))
                SuwayomiField(password, { password = it }, t("Password", "Contraseña"), KeyboardType.Password, ImeAction.Done, password = true, enabled = !busy, submit = submit)
            } else if (authMode == SuwayomiAuthMode.BEARER) {
                Spacer(Modifier.height(12.dp))
                SuwayomiField(bearerToken, { bearerToken = it }, t("Bearer access token", "Token de acceso Bearer"), KeyboardType.Password, ImeAction.Done, password = true, enabled = !busy, submit = submit)
            }

            if (testResult != null) {
                Text(testResult, Modifier.padding(top = 14.dp), color = Ink.Accent, style = MaterialTheme.typography.bodyMedium)
            }
            if (error != null) {
                Text(error, Modifier.padding(top = 14.dp), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(24.dp))
            if (onTestConnection != null) {
                OutlinedButton(
                    onClick = {
                        if (!busy && hasValidRoute && credentialsValid) {
                            focus.clearFocus()
                            onTestConnection(sanitizedRoutes(), authMode, username, password, bearerToken)
                        }
                    },
                    enabled = !busy && hasValidRoute && credentialsValid,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(t("Test connection", "Probar conexión"), color = Ink.Text, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(10.dp))
            }
            Button(
                onClick = submit,
                enabled = !busy && hasValidRoute && credentialsValid,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.OnAccent)
                } else {
                    Text(
                        when {
                            existing != null -> t("Save Suwayomi server", "Guardar servidor Suwayomi")
                            isAdding -> t("Add Suwayomi server", "Añadir servidor Suwayomi")
                            else -> t("Connect Suwayomi", "Conectar Suwayomi")
                        },
                    )
                    Spacer(Modifier.width(10.dp))
                    Icon(Symbols.Forward, null, Modifier.size(18.dp))
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(t("Credentials and tokens stay encrypted in Android Keystore.", "Las credenciales y los tokens permanecen cifrados en Android Keystore."), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
            }

            if (onRemove != null) {
                Spacer(Modifier.height(16.dp))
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

@Composable
private fun SuwayomiField(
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
    var revealed by remember(password) { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = change,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        shape = RoundedCornerShape(14.dp),
        trailingIcon = trailing ?: if (password) {
            {
                IconButton(onClick = { revealed = !revealed }, enabled = enabled) {
                    Icon(
                        if (revealed) Symbols.EyeOff else Symbols.Eye,
                        if (revealed) t("Hide secret", "Ocultar clave") else t("Show secret", "Mostrar clave"),
                        Modifier.size(18.dp),
                        tint = Ink.Muted,
                    )
                }
            }
        } else null,
        visualTransformation = if (password && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Ink.Surface,
            focusedContainerColor = Ink.Surface,
            unfocusedBorderColor = Ink.Line,
            focusedBorderColor = Ink.Accent,
            unfocusedLabelColor = Ink.Muted,
        ),
    )
}
