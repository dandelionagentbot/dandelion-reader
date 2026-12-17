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
import app.dandelion.reader.network.ShelfmarkConnection

@Composable
fun ShelfmarkConnectionScreen(
    existing: ShelfmarkConnection?,
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onConnect: (address: String, apiKey: String, allowHttp: Boolean, name: String) -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    var address by rememberSaveable(existing?.normalizedEndpoint) { mutableStateOf(existing?.normalizedEndpoint.orEmpty()) }
    var allowHttp by rememberSaveable(existing?.normalizedEndpoint) { mutableStateOf(existing?.allowHttp ?: false) }
    var name by rememberSaveable(existing?.normalizedEndpoint) { mutableStateOf(existing?.name.orEmpty()) }
    // Keep the API key strictly in transient composition state (never SavedStateHandle).
    var apiKey by remember(existing?.normalizedEndpoint) { mutableStateOf(existing?.apiKey.orEmpty()) }
    var confirmRemove by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val canSubmit = address.isNotBlank() && apiKey.isNotBlank()
    val submit = {
        if (!busy && canSubmit) {
            focus.clearFocus()
            onConnect(
                address.trim(),
                apiKey.trim(),
                allowHttp && address.trim().startsWith("http://", ignoreCase = true),
                name.trim(),
            )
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

            ShelfmarkField(
                value = address,
                onChange = { address = it },
                label = "Server URL",
                placeholder = "shelf.example.com",
                type = KeyboardType.Uri,
                action = ImeAction.Next,
                enabled = !busy,
            )

            if (address.trim().startsWith("http://", ignoreCase = true)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .toggleable(
                            value = allowHttp,
                            enabled = !busy,
                            role = Role.Checkbox,
                            onValueChange = { allowHttp = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(allowHttp, onCheckedChange = null, enabled = !busy, modifier = Modifier.padding(12.dp))
                    Column {
                        Text("Trust this HTTP server", style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                        Text("Your API key will travel without encryption.", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    }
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
                label = "API Key (SHELFMARK_API_KEY)",
                placeholder = "Paste your API key",
                type = KeyboardType.Password,
                action = ImeAction.Done,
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

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = submit,
                enabled = !busy && canSubmit,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.Background),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.Background)
                } else {
                    Text(if (existing != null) "Save Shelfmark" else "Connect Shelfmark")
                    Spacer(Modifier.width(10.dp))
                    Icon(Symbols.Forward, null, Modifier.size(18.dp))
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
