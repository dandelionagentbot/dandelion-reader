package app.dandelion.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.dandelion.reader.i18n.t
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.network.ShelfmarkConnection

@Composable
fun ShelfmarkConnectionScreen(
    existing: ShelfmarkConnection?,
    busy: Boolean,
    error: String?,
    testResult: String? = null,
    onBack: () -> Unit,
    onConnect: (routes: List<RouteDraft>, apiKey: String, name: String) -> Unit,
    onTestConnection: ((routes: List<RouteDraft>, apiKey: String) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val initialRoutes = remember(existing?.normalizedEndpoint) {
        existing?.allRoutes?.map { RouteDraft(it.endpoint, it.allowHttp) } ?: listOf(RouteDraft("", false))
    }
    var routes by rememberSaveable(existing?.normalizedEndpoint, stateSaver = RouteDraftListSaver) { mutableStateOf(initialRoutes) }
    var name by rememberSaveable(existing?.normalizedEndpoint) { mutableStateOf(existing?.name.orEmpty()) }
    // Keep the API key strictly in transient composition state (never SavedStateHandle).
    var apiKey by remember(existing?.normalizedEndpoint) { mutableStateOf(existing?.apiKey.orEmpty()) }
    var confirmRemove by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val hasValidRoute = routes.any { it.address.isNotBlank() }
    val sanitizedRoutes = {
        routes.filter { it.address.isNotBlank() }.map { draft ->
            RouteDraft(draft.address.trim(), draft.allowHttp && draft.address.trim().startsWith("http://", ignoreCase = true))
        }
    }
    val submit = {
        if (!busy && hasValidRoute) {
            focus.clearFocus()
            onConnect(sanitizedRoutes(), apiKey.trim(), name.trim())
        }
    }

    BackHandler(onBack = onBack)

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
                eyebrow = t("BOOK DOWNLOADER", "DESCARGA DE LIBROS"),
                title = "Shelfmark",
                subtitle = t(
                    "Search books and send downloads straight to your Calibre-Web-Automated library.",
                    "Busca libros y envía descargas directamente a tu biblioteca de Calibre-Web-Automated.",
                ),
                canGoBack = true,
                onBack = onBack,
            )

            EditorialRouteFields(
                routes = routes,
                onRoutesChange = { routes = it },
                urlPlaceholder = "https://shelf.example.com",
                httpWarningSubtitle = t("Your API key will travel without encryption.", "Tu clave API viajará sin cifrar."),
                enabled = !busy,
            )

            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = name,
                onValueChange = { name = it },
                label = t("Server name (optional)", "Nombre del servidor (opcional)"),
                placeholder = t("Home Shelfmark", "Shelfmark de casa"),
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
                enabled = !busy,
            )
            Spacer(Modifier.height(18.dp))
            EditorialFormField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = t("API Key (optional for open LAN)", "Clave API (opcional en red local abierta)"),
                placeholder = t("Paste SHELFMARK_API_KEY", "Pega SHELFMARK_API_KEY"),
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                password = true,
                enabled = !busy,
                onSubmit = submit,
            )

            if (error != null) {
                Text(
                    error,
                    Modifier.padding(top = 16.dp),
                    color = Ink.Error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (testResult != null && error == null) {
                Text(
                    testResult,
                    Modifier.padding(top = 16.dp),
                    color = Ink.Accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(28.dp))
            EditorialConnectionActions(
                primaryLabel = if (existing != null) t("Save Shelfmark", "Guardar Shelfmark") else t("Connect Shelfmark", "Conectar Shelfmark"),
                enabled = hasValidRoute,
                busy = busy,
                onPrimary = submit,
                onTestConnection = onTestConnection?.let { test ->
                    {
                        focus.clearFocus()
                        test(sanitizedRoutes(), apiKey.trim())
                    }
                },
            )

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(
                    t(
                        "Stored encrypted in Android Keystore and isolated from Calibre-Web.",
                        "Guardado cifrado en Android Keystore y aislado de Calibre-Web.",
                    ),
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
                    Text(t("Disconnect Shelfmark", "Desconectar Shelfmark"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }

    if (confirmRemove && onRemove != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(t("Disconnect Shelfmark?", "¿Desconectar Shelfmark?")) },
            text = {
                Text(
                    t(
                        "Your saved Shelfmark URL and API key will be removed from this device. Your library books stay untouched.",
                        "Se eliminarán de este dispositivo la URL y la clave API de Shelfmark. Los libros de tu biblioteca permanecerán intactos.",
                    ),
                )
            },
            confirmButton = { TextButton({ confirmRemove = false; onRemove() }) { Text(t("Disconnect", "Desconectar"), color = Ink.Error) } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text(t("Cancel", "Cancelar")) } },
            containerColor = Ink.Surface,
        )
    }
}
