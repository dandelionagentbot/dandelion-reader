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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.R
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
    var showApiKey by remember { mutableStateOf(false) }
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
            IconButton(onBack, Modifier.padding(top = 4.dp).offset(x = (-12).dp)) {
                Icon(Symbols.Back, "Back", tint = Ink.Text)
            }
            Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(96.dp).offset(x = (-16).dp))
            Text("Shelfmark", style = MaterialTheme.typography.displaySmall, color = Ink.Text)
            Spacer(Modifier.height(10.dp))
            Text(
                "Search books and send downloads straight to your Calibre-Web-Automated library.",
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.Muted,
            )
            Spacer(Modifier.height(34.dp))
            Text("BOOK DOWNLOADER", style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
            Spacer(Modifier.height(16.dp))

            routes.forEachIndexed { index, draft ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                ShelfmarkField(
                    value = draft.address,
                    onChange = { updated ->
                        routes = routes.toMutableList().also { list -> list[index] = list[index].copy(address = updated) }
                    },
                    label = if (index == 0) "Server URL" else "Backup route ${index + 1} URL",
                    placeholder = "shelf.example.com",
                    type = KeyboardType.Uri,
                    action = ImeAction.Next,
                    enabled = !busy,
                    trailing = if (index > 0) {
                        {
                            IconButton(
                                onClick = { routes = routes.filterIndexed { i, _ -> i != index } },
                                enabled = !busy,
                            ) { Icon(Symbols.Close, "Remove route", Modifier.size(18.dp), tint = Ink.Muted) }
                        }
                    } else null,
                )
                if (looksLikeBareLanAddress(draft.address)) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "No scheme defaults to HTTPS. Using local HTTP?",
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
                            Text("Use http://", style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                        }
                    }
                }
                if (draft.address.trim().startsWith("http://", ignoreCase = true)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .toggleable(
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
                            Text("Trust this HTTP server", style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                            Text("Your API key will travel without encryption.", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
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
                    Text("Add backup route (LAN, Tailscale…)", style = MaterialTheme.typography.labelMedium, color = Ink.Accent)
                }
            }

            Spacer(Modifier.height(12.dp))
            ShelfmarkField(
                value = name,
                onChange = { name = it },
                label = "Server name (optional)",
                placeholder = "Home Shelfmark",
                type = KeyboardType.Text,
                action = ImeAction.Next,
                enabled = !busy,
            )
            Spacer(Modifier.height(12.dp))
            ShelfmarkField(
                value = apiKey,
                onChange = { apiKey = it },
                label = "API Key (optional for open LAN)",
                placeholder = "Paste SHELFMARK_API_KEY",
                type = KeyboardType.Password,
                action = ImeAction.Done,
                password = !showApiKey,
                enabled = !busy,
                onSubmit = submit,
                trailing = {
                    IconButton(onClick = { showApiKey = !showApiKey }, enabled = !busy) {
                        Icon(
                            if (showApiKey) Symbols.EyeOff else Symbols.Eye,
                            contentDescription = if (showApiKey) "Hide API key" else "Show API key",
                            modifier = Modifier.size(19.dp),
                            tint = Ink.Muted,
                        )
                    }
                },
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
                    Modifier.padding(top = 14.dp),
                    color = Ink.Accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = submit,
                enabled = !busy && hasValidRoute,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.OnAccent)
                } else {
                    Text(if (existing != null) "Save Shelfmark" else "Connect Shelfmark")
                    Spacer(Modifier.width(10.dp))
                    Icon(Symbols.Forward, null, Modifier.size(18.dp))
                }
            }

            if (onTestConnection != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        focus.clearFocus()
                        onTestConnection(sanitizedRoutes(), apiKey.trim())
                    },
                    enabled = !busy && hasValidRoute,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(.5.dp, Ink.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Text),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text("Test connection", style = MaterialTheme.typography.labelLarge)
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(
                    "Stored encrypted in Android Keystore and isolated from Calibre-Web.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                )
            }

            if (onRemove != null) {
                Spacer(Modifier.height(16.dp))
                TextButton(
                    onClick = { confirmRemove = true },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text("Disconnect Shelfmark", color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }

    if (confirmRemove && onRemove != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Disconnect Shelfmark?") },
            text = { Text("Your saved Shelfmark URL and API key will be removed from this device. Your library books stay untouched.") },
            confirmButton = { TextButton({ confirmRemove = false; onRemove() }) { Text("Disconnect", color = Ink.Error) } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text("Cancel") } },
            containerColor = Ink.Surface,
        )
    }
}

@Composable
private fun ShelfmarkField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    placeholder: String,
    type: KeyboardType,
    action: ImeAction,
    password: Boolean = false,
    enabled: Boolean = true,
    onSubmit: () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = Ink.Muted.copy(alpha = .65f)) },
        shape = RoundedCornerShape(14.dp),
        trailingIcon = trailing,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Ink.Surface,
            focusedContainerColor = Ink.Surface,
            unfocusedBorderColor = Ink.Line,
            focusedBorderColor = Ink.Accent,
            unfocusedLabelColor = Ink.Muted,
        ),
    )
}
