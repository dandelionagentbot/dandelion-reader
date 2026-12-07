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
import app.dandelion.reader.network.Connection

@Composable
fun ConnectionScreen(existing: Connection?, busy: Boolean, error: String?, onBack: () -> Unit, onConnect: (String, String, String, Boolean) -> Unit) {
    var address by rememberSaveable { mutableStateOf(existing?.endpoint.orEmpty()) }
    var username by remember { mutableStateOf(existing?.username.orEmpty()) }
    // Passwords deliberately never enter SavedStateHandle, a saved Bundle, or screenshots of a revealed field.
    var password by remember { mutableStateOf(existing?.password.orEmpty()) }
    var approveHttp by rememberSaveable { mutableStateOf(existing?.allowHttp ?: false) }
    val focus = LocalFocusManager.current
    val submit = {
        if (!busy && address.isNotBlank()) {
            focus.clearFocus()
            val allowHttp = approveHttp && address.trim().startsWith("http://", true)
            onConnect(address, username, password, allowHttp)
        }
    }
    if (existing != null) BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize().background(Ink.Background).safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = 28.dp), horizontalAlignment = Alignment.Start) {
        if (existing != null) IconButton(onBack, Modifier.padding(top = 4.dp).offset(x = (-12).dp)) { Icon(Symbols.Back, "Back", tint = Ink.Text) }
        else Spacer(Modifier.height(42.dp))
        Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(110.dp).offset(x = (-18).dp))
        Text("Dandelion Reader", style = MaterialTheme.typography.displaySmall, color = Ink.Text)
        Spacer(Modifier.height(12.dp))
        Text("Your books. A little closer.", style = MaterialTheme.typography.bodyLarge, color = Ink.Muted)
        Spacer(Modifier.height(42.dp))
        Text("CALIBRE-WEB", style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
        Spacer(Modifier.height(16.dp))
        ConnectionField(address, { address = it }, "Server URL", KeyboardType.Uri, ImeAction.Next, enabled = !busy)
        Spacer(Modifier.height(12.dp))
        ConnectionField(username, { username = it }, "Username", KeyboardType.Text, ImeAction.Next, enabled = !busy)
        Spacer(Modifier.height(12.dp))
        ConnectionField(password, { password = it }, "Password", KeyboardType.Password, ImeAction.Done, true, !busy, submit)
        if (address.trim().startsWith("http://", true)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).toggleable(value = approveHttp, enabled = !busy, role = Role.Checkbox, onValueChange = { approveHttp = it }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(approveHttp, onCheckedChange = null, enabled = !busy, modifier = Modifier.padding(12.dp))
                Column { Text("Trust this HTTP server", style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                    Text("Credentials travel without encryption.", style = MaterialTheme.typography.bodySmall, color = Ink.Muted) }
            }
        }
        if (error != null) Text(error, Modifier.padding(top = 16.dp), color = Ink.Error, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
        Button(submit, enabled = !busy && address.isNotBlank(), shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.Background)) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.Background)
            else { Text(if (existing == null) "Connect to library" else "Save connection"); Spacer(Modifier.width(10.dp)); Icon(Symbols.Forward, null, Modifier.size(18.dp)) }
        }
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
            Spacer(Modifier.width(7.dp))
            Text("Stored securely on this device.", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
        }
        Spacer(Modifier.height(36.dp))
    }
    }
}

@Composable
private fun ConnectionField(value: String, change: (String) -> Unit, label: String, type: KeyboardType, action: ImeAction,
                            password: Boolean = false, enabled: Boolean = true, submit: () -> Unit = {}) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, shape = RoundedCornerShape(14.dp),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Ink.Surface, focusedContainerColor = Ink.Surface,
            unfocusedBorderColor = Ink.Line, focusedBorderColor = Ink.Accent, unfocusedLabelColor = Ink.Muted))
}
