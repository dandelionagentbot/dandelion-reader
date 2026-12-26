package app.dandelion.reader.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import kotlinx.coroutines.launch

object OpenRouterModelCache {
    @Volatile
    private var cachedModels: List<OpenRouterModel> = emptyList()

    @Volatile
    private var fetchedAtMs: Long = 0L

    private const val TTL_MS = 5 * 60_000L

    fun getFresh(): List<OpenRouterModel>? {
        val list = cachedModels
        if (list.isEmpty()) return null
        return if (System.currentTimeMillis() - fetchedAtMs < TTL_MS) list else null
    }

    fun put(models: List<OpenRouterModel>) {
        cachedModels = models
        fetchedAtMs = System.currentTimeMillis()
    }
}

private fun formatCompactBytes(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    bytes >= 1024 -> "${(bytes / 1024).coerceAtLeast(1)} KB"
    else -> "$bytes B"
}

/**
 * Editorial OpenRouter configuration panel (API key + searchable file-capable model picker).
 * Shared across Android settings sheets, Desktop settings, and in-reader configuration modals.
 */
@Composable
fun OpenRouterConfigPanel(
    currentConfig: OpenRouterConfig,
    onSave: (OpenRouterConfig) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    client: OpenRouterClient = remember { OpenRouterClient() },
    initialModelsOverride: List<OpenRouterModel>? = null,
    securityHint: String = t(
        "Stored locally with device encryption.",
        "Guardada localmente con cifrado del dispositivo.",
    ),
) {
    val scope = rememberCoroutineScope()
    var apiKey by remember(currentConfig.apiKey) { mutableStateOf(currentConfig.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var modelSlug by remember(currentConfig.modelSlug) { mutableStateOf(currentConfig.modelSlug) }
    var modelName by remember(currentConfig.modelName) { mutableStateOf(currentConfig.modelName) }
    var searchQuery by remember { mutableStateOf("") }
    var models by remember {
        mutableStateOf(initialModelsOverride ?: OpenRouterModelCache.getFresh().orEmpty())
    }
    var loadingModels by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    fun refreshModels(force: Boolean) {
        if (initialModelsOverride != null && !force) return
        if (!force) {
            OpenRouterModelCache.getFresh()?.let { cached ->
                models = cached
                return
            }
        }
        scope.launch {
            loadingModels = true
            loadError = null
            runCatching { client.fetchFileCapableModels(apiKey.takeIf { it.isNotBlank() }) }
                .onSuccess { fetched ->
                    OpenRouterModelCache.put(fetched)
                    models = fetched
                }
                .onFailure { err ->
                    loadError = err.message ?: tr("Could not load OpenRouter models.", "No se pudieron cargar los modelos de OpenRouter.")
                }
            loadingModels = false
        }
    }

    LaunchedEffect(Unit) {
        if (models.isEmpty() && initialModelsOverride == null) {
            refreshModels(force = false)
        }
    }

    val filteredModels = remember(models, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) models
        else models.filter { m ->
            m.id.lowercase().contains(q) || m.name.lowercase().contains(q)
        }
    }

    val selectedKnownModel = remember(models, modelSlug) {
        models.firstOrNull { it.id.equals(modelSlug.trim(), ignoreCase = true) }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // API key input
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = t("OpenRouter API key", "Clave API de OpenRouter"),
                style = MaterialTheme.typography.labelMedium,
                color = Ink.Muted,
            )
            EditorialTextInputRow(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = "sk-or-v1-…",
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    IconButton(
                        onClick = { showKey = !showKey },
                        modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            imageVector = if (showKey) Symbols.EyeOff else Symbols.Eye,
                            contentDescription = if (showKey) t("Hide key", "Ocultar clave") else t("Show key", "Mostrar clave"),
                            tint = Ink.Muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
            )
            Text(
                text = securityHint,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Muted.copy(alpha = 0.85f),
            )
        }

        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)

        // Selected model slug + catalog refresh
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = t("Model slug (file input)", "Slug del modelo (entrada de archivos)"),
                        style = MaterialTheme.typography.labelMedium,
                        color = Ink.Muted,
                    )
                    Text(
                        text = t(
                            "Only models supporting native file input are listed",
                            "Solo se muestran modelos compatibles con entrada nativa de archivos",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Muted.copy(alpha = 0.78f),
                    )
                }
                IconButton(
                    onClick = { refreshModels(force = true) },
                    enabled = !loadingModels,
                    modifier = Modifier.size(34.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(strokeWidth = 1.8.dp, color = Ink.Accent, modifier = Modifier.size(15.dp))
                    } else {
                        Icon(Symbols.Refresh, t("Refresh models", "Actualizar modelos"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            EditorialTextInputRow(
                value = modelSlug,
                onValueChange = { next ->
                    modelSlug = next
                    val matched = models.firstOrNull { it.id.equals(next.trim(), ignoreCase = true) }
                    modelName = matched?.name.orEmpty()
                },
                placeholder = "anthropic/claude-sonnet-4",
                monospace = true,
            )

            if (models.isNotEmpty() && modelSlug.isNotBlank() && selectedKnownModel == null) {
                Text(
                    text = t(
                        "Slug not found in OpenRouter's file-input catalog — verify it supports file attachments.",
                        "Slug no encontrado en el catálogo con entrada de archivos de OpenRouter — comprueba que admite adjuntos.",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Warm,
                )
            }
        }

        // Catalog filter & model list
        EditorialTextInputRow(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = t("Filter file-capable models…", "Filtrar modelos con entrada de archivos…"),
            leading = {
                Icon(Symbols.Search, null, tint = Ink.Muted, modifier = Modifier.size(15.dp))
            },
            trailing = if (searchQuery.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.size(28.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(Symbols.Close, t("Clear", "Borrar"), tint = Ink.Muted, modifier = Modifier.size(14.dp))
                    }
                }
            } else null,
        )

        if (loadError != null) {
            Text(loadError!!, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
        } else {
            val countText = when {
                loadingModels && models.isEmpty() -> t("Loading file-capable models…", "Cargando modelos compatibles…")
                else -> t(
                    "${filteredModels.size} file-capable models",
                    "${filteredModels.size} modelos con entrada de archivos",
                )
            }
            Text(countText, style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 300.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.Background.copy(alpha = 0.5f))
                .border(0.75.dp, Ink.Line.copy(alpha = 0.65f), RoundedCornerShape(12.dp)),
        ) {
            when {
                loadingModels && models.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.dp, color = Ink.Accent, modifier = Modifier.size(22.dp))
                    }
                }
                filteredModels.isEmpty() -> {
                    Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                        Text(
                            t("No matching file-capable models.", "No hay modelos compatibles que coincidan."),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                        )
                    }
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(filteredModels, key = { it.id }) { item ->
                            val selected = item.id.equals(modelSlug.trim(), ignoreCase = true)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (selected) Ink.Accent.copy(alpha = 0.13f) else Color.Transparent)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable {
                                        modelSlug = item.id
                                        modelName = item.name
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) Ink.Accent else Ink.Text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (selected) {
                                        Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp))
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                val meta = buildList {
                                    add(item.id)
                                    val ctx = item.contextLabel()
                                    if (ctx.isNotEmpty()) add(ctx)
                                    val price = item.priceLabel()
                                    if (price.isNotEmpty()) add(price)
                                    if (item.supportsTools) add(tr("Tools", "Herramientas"))
                                }.joinToString(" · ")
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Ink.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                        }
                    }
                }
            }
        }

        // Actions footer
        val canSave = apiKey.trim().isNotEmpty() && modelSlug.trim().isNotEmpty()
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (currentConfig.isConfigured) {
                TextButton(
                    onClick = {
                        apiKey = ""
                        modelSlug = ""
                        modelName = ""
                        onClear()
                        onDismiss?.invoke()
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(t("Remove", "Eliminar"), color = Ink.Error, style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.weight(1f))
            if (onDismiss != null) {
                TextButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(t("Cancel", "Cancelar"), color = Ink.Muted, style = MaterialTheme.typography.labelLarge)
                }
            }
            Button(
                onClick = {
                    val matchedName = selectedKnownModel?.name ?: modelName
                    onSave(
                        OpenRouterConfig(
                            apiKey = apiKey.trim(),
                            modelSlug = modelSlug.trim(),
                            modelName = matchedName.trim(),
                        ),
                    )
                    onDismiss?.invoke()
                },
                enabled = canSave,
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Text(t("Save", "Guardar"), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * Refined editorial AI conversation panel shared across Android reader sheets and Desktop docked reader panels.
 * Uses cohesive 12–16dp rounded surfaces, warm tonal hierarchy, and zero pill clutter.
 */
@Composable
fun ReaderAiConversationPanel(
    state: ReaderAiState,
    config: OpenRouterConfig,
    bookTitle: String,
    currentPageZeroBased: Int,
    totalPages: Int,
    isEpub: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onResetContext: () -> Unit,
    onAttachPages: suspend (List<Int>) -> Result<Unit>,
    onRemoveAttachment: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    onClose: (() -> Unit)? = null,
    enterSends: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var showAttachPicker by remember { mutableStateOf(false) }
    var customRangeText by remember { mutableStateOf("") }
    var attachBusy by remember { mutableStateOf(false) }
    var attachError by remember { mutableStateOf<String?>(null) }
    var composerFocused by remember { mutableStateOf(false) }

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.text?.length, state.messages.lastOrNull()?.toolTraces?.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    fun triggerAttach(zeroBasedPages: List<Int>) {
        if (attachBusy || zeroBasedPages.isEmpty()) return
        scope.launch {
            attachBusy = true
            attachError = null
            onAttachPages(zeroBasedPages)
                .onSuccess {
                    customRangeText = ""
                    showAttachPicker = false
                }
                .onFailure { err ->
                    attachError = err.message ?: tr("Could not attach pages.", "No se pudieron adjuntar las páginas.")
                }
            attachBusy = false
        }
    }

    Column(modifier = modifier) {
        if (showHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Accent.copy(alpha = 0.13f))
                        .border(0.75.dp, Ink.Accent.copy(alpha = 0.28f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Symbols.Sparkle, null, tint = Ink.Accent, modifier = Modifier.size(16.dp))
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 2.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = t("AI Assistant", "Asistente IA"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = if (config.isConfigured) config.modelSlug else t("Configure OpenRouter…", "Configurar OpenRouter…"),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (config.isConfigured) Ink.Muted else Ink.Accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            Symbols.Down,
                            contentDescription = null,
                            tint = if (config.isConfigured) Ink.Muted.copy(alpha = 0.7f) else Ink.Accent,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }

                // Reset context action (always accessible on the chat box)
                val resetDesc = t("Reset context", "Reiniciar contexto")
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (state.hasConversation) Ink.Raised.copy(alpha = 0.65f) else Color.Transparent)
                        .then(
                            if (state.hasConversation) {
                                Modifier
                                    .border(0.75.dp, Ink.Line.copy(alpha = 0.65f), RoundedCornerShape(9.dp))
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onResetContext)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                        .semantics { contentDescription = resetDesc },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Symbols.Restart,
                        contentDescription = null,
                        tint = if (state.hasConversation) Ink.Text else Ink.Muted.copy(alpha = 0.38f),
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = t("Reset", "Reiniciar"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (state.hasConversation) Ink.Text else Ink.Muted.copy(alpha = 0.38f),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(onClick = onOpenSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Symbols.Settings, t("OpenRouter settings", "Ajustes de OpenRouter"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                }

                if (onClose != null) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
            HorizontalDivider(color = Ink.Line.copy(alpha = 0.55f), thickness = 0.5.dp)
        }

        // Body: setup prompt, empty welcome card, or message thread
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                !config.isConfigured && state.messages.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Ink.Raised.copy(alpha = 0.45f),
                            border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Ink.Accent.copy(alpha = 0.14f))
                                        .border(0.75.dp, Ink.Accent.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Symbols.Sparkle, null, tint = Ink.Accent, modifier = Modifier.size(20.dp))
                                }
                                Text(
                                    text = t("Connect OpenRouter", "Conectar OpenRouter"),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink.Text,
                                )
                                Text(
                                    text = t(
                                        "Save your OpenRouter API key locally and pick a file-capable model to explain passages, attach native PDF pages, run Python, and search the web.",
                                        "Guarda tu clave API de OpenRouter localmente y elige un modelo compatible con archivos para explicar pasajes, adjuntar páginas PDF nativas, ejecutar Python y buscar en la web.",
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 20.sp,
                                    color = Ink.Muted,
                                )
                                Spacer(Modifier.height(4.dp))
                                Button(
                                    onClick = onOpenSettings,
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(t("Configure OpenRouter", "Configurar OpenRouter"), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }

                state.messages.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Ink.Accent.copy(alpha = 0.12f))
                                        .border(0.75.dp, Ink.Accent.copy(alpha = 0.26f), RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Symbols.Sparkle, null, tint = Ink.Accent, modifier = Modifier.size(19.dp))
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = bookTitle.ifBlank { t("Reading Assistant", "Asistente de lectura") },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink.Text,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = t(
                                        "Ask about a concept or edit your selected passage below. Context clears automatically when you close this file.",
                                        "Pregunta sobre cualquier concepto o edita el pasaje seleccionado abajo. El contexto se limpia automáticamente al cerrar este archivo.",
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 20.sp,
                                    color = Ink.Muted,
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Ink.Raised.copy(alpha = 0.42f),
                                border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    CapabilityRow(
                                        icon = Symbols.File,
                                        text = if (isEpub) {
                                            t("Attach book chapters as direct reading context", "Adjunta capítulos del libro como contexto directo")
                                        } else {
                                            t("Attach native PDF pages directly (no conversion)", "Adjunta páginas PDF nativas directamente (sin conversión)")
                                        },
                                    )
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                                    CapabilityRow(
                                        icon = Symbols.Terminal,
                                        text = t("Sandboxed local Python for calculations & proofs", "Python local aislado para cálculos y demostraciones"),
                                    )
                                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                                    CapabilityRow(
                                        icon = Symbols.Browse,
                                        text = t("Automatic keyless web search across rotating providers", "Búsqueda web gratuita automática con rotación de proveedores"),
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(state.messages, key = { it.id }) { msg ->
                            when (msg.role) {
                                ReaderAiRole.USER -> {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = Ink.Raised.copy(alpha = 0.68f),
                                        border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.58f)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(IntrinsicSize.Min)
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(3.dp)
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(Ink.Accent),
                                            )
                                            Spacer(Modifier.width(11.dp))
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (msg.attachmentLabels.isNotEmpty()) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Icon(Symbols.File, null, tint = Ink.Accent, modifier = Modifier.size(13.dp))
                                                        Text(
                                                            text = msg.attachmentLabels.joinToString(" · "),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Medium,
                                                            color = Ink.Accent,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = msg.text,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    lineHeight = 21.sp,
                                                    color = Ink.Text,
                                                )
                                            }
                                        }
                                    }
                                }

                                ReaderAiRole.ASSISTANT -> {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        for (trace in msg.toolTraces) {
                                            ReaderAiToolTraceRow(trace = trace)
                                        }
                                        if (msg.text.isNotBlank()) {
                                            AiMarkdownText(
                                                markdown = msg.text,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End,
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .pointerHoverIcon(PointerIcon.Hand)
                                                        .clickable { clipboard.setText(AnnotatedString(msg.text)) }
                                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    Icon(Symbols.Copy, t("Copy answer", "Copiar respuesta"), tint = Ink.Muted, modifier = Modifier.size(12.dp))
                                                    Text(t("Copy", "Copiar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
                                                }
                                            }
                                        }
                                        if (!msg.error.isNullOrBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = Ink.Error.copy(alpha = 0.14f),
                                                border = BorderStroke(0.75.dp, Ink.Error.copy(alpha = 0.45f)),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    text = msg.error,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Ink.Error,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (state.isRunning && !state.statusLabel.isNullOrBlank()) {
                            item(key = "live-status") {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Ink.Raised.copy(alpha = 0.5f),
                                    border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.55f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            strokeWidth = 1.8.dp,
                                            color = Ink.Accent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = state.statusLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Ink.Text.copy(alpha = 0.9f),
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = t("Stop", "Detener"),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = Ink.Error,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(7.dp))
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable(onClick = onStop)
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Global error banner (e.g. unconfigured key when trying to send)
        if (!state.error.isNullOrBlank() && state.messages.lastOrNull()?.error != state.error) {
            Text(
                text = state.error,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Error,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
            )
        }

        // Bottom composer dock (softly elevated card + expandable attach drawer)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Expandable Page / Chapter attachment drawer
            AnimatedVisibility(
                visible = showAttachPicker && totalPages > 0,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Ink.Raised.copy(alpha = 0.55f),
                    border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (isEpub) {
                                    t("Attach chapters as context", "Adjuntar capítulos como contexto")
                                } else {
                                    t("Attach native PDF pages (no conversion)", "Adjuntar páginas PDF nativas (sin conversión)")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = Ink.Muted,
                                modifier = Modifier.weight(1f),
                            )
                            if (attachBusy) {
                                CircularProgressIndicator(strokeWidth = 1.6.dp, color = Ink.Accent, modifier = Modifier.size(13.dp))
                            }
                        }

                        // Quick 1-tap flat segmented tray
                        val cur = currentPageZeroBased.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                        val quickPresets = buildList {
                            add(
                                (if (isEpub) t("Ch. ${cur + 1}", "Cap. ${cur + 1}") else t("Page ${cur + 1}", "Pág. ${cur + 1}")) to listOf(cur),
                            )
                            if (cur > 0) {
                                add(
                                    (if (isEpub) t("Ch. $cur–${cur + 1}", "Caps. $cur–${cur + 1}") else t("pp. $cur–${cur + 1}", "págs. $cur–${cur + 1}")) to listOf(cur - 1, cur),
                                )
                            }
                            if (totalPages >= 2) {
                                val start = (cur - 1).coerceAtLeast(0)
                                val end = (cur + 1).coerceAtMost(totalPages - 1)
                                val span = (start..end).toList()
                                if (span.size >= 2 && !(cur > 0 && span == listOf(cur - 1, cur))) {
                                    add(
                                        (if (isEpub) t("Ch. ${start + 1}–${end + 1}", "Caps. ${start + 1}–${end + 1}") else t("pp. ${start + 1}–${end + 1}", "págs. ${start + 1}–${end + 1}")) to span,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Ink.Background.copy(alpha = 0.55f))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            quickPresets.forEach { (label, pages) ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Ink.Surface.copy(alpha = 0.85f))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable(enabled = !attachBusy) { triggerAttach(pages) }
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = Ink.Text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        // Custom page range row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            EditorialTextInputRow(
                                value = customRangeText,
                                onValueChange = { customRangeText = it; attachError = null },
                                placeholder = if (isEpub) {
                                    t("Chapters (1–$totalPages), e.g. 2, 4-5", "Capítulos (1–$totalPages), p. ej. 2, 4-5")
                                } else {
                                    t("Pages (1–$totalPages), e.g. 4, 6-8", "Páginas (1–$totalPages), p. ej. 4, 6-8")
                                },
                                modifier = Modifier.weight(1f),
                                onSubmit = {
                                    PageRangeParser.parseOneBased(customRangeText, totalPages)
                                        .onSuccess(::triggerAttach)
                                        .onFailure { attachError = it.message }
                                },
                            )
                            TextButton(
                                onClick = {
                                    PageRangeParser.parseOneBased(customRangeText, totalPages)
                                        .onSuccess(::triggerAttach)
                                        .onFailure { attachError = it.message }
                                },
                                enabled = !attachBusy && customRangeText.isNotBlank(),
                                shape = RoundedCornerShape(9.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(t("Attach", "Adjuntar"), color = Ink.Accent, style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        if (attachError != null) {
                            Text(attachError!!, style = MaterialTheme.typography.labelSmall, color = Ink.Error)
                        }
                    }
                }
            }

            // Pending attachments inline strip (refined rounded cards, zero capsule pills)
            if (state.pendingAttachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.pendingAttachments.forEach { att ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Ink.Raised.copy(alpha = 0.78f),
                            border = BorderStroke(0.75.dp, Ink.Line.copy(alpha = 0.72f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Ink.Accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Symbols.File, null, tint = Ink.Accent, modifier = Modifier.size(12.dp))
                                }
                                Column {
                                    Text(
                                        text = att.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = Ink.Text,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = formatCompactBytes(att.sizeBytes),
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        color = Ink.Muted,
                                        maxLines = 1,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { onRemoveAttachment(att.id) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Symbols.Close,
                                        contentDescription = t("Remove attachment", "Quitar adjunto"),
                                        tint = Ink.Muted,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Elevated rounded prompt composer card
            val canSend = !state.isRunning && config.isConfigured &&
                (state.draftPrompt.isNotBlank() || state.pendingAttachments.isNotEmpty())
            val composerBorder = if (composerFocused) Ink.Accent.copy(alpha = 0.65f) else Ink.Line.copy(alpha = 0.85f)
            val composerColor = Ink.Raised.copy(alpha = 0.72f).compositeOver(Ink.Surface)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = composerColor,
                border = BorderStroke(if (composerFocused) 1.dp else 0.75.dp, composerBorder),
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
                ) {
                    BasicTextField(
                        value = state.draftPrompt,
                        onValueChange = onDraftChange,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = Ink.Text,
                            lineHeight = 21.sp,
                        ),
                        cursorBrush = SolidColor(Ink.Accent),
                        maxLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 42.dp, max = 140.dp)
                            .onFocusChanged { composerFocused = it.isFocused }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val isEnter = ev.key == Key.Enter || ev.key == Key.NumPadEnter
                                when {
                                    isEnter && ev.isCtrlPressed && canSend -> {
                                        onSend()
                                        true
                                    }
                                    isEnter && enterSends && !ev.isShiftPressed && !ev.isAltPressed && !ev.isMetaPressed && canSend -> {
                                        onSend()
                                        true
                                    }
                                    else -> false
                                }
                            },
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.TopStart) {
                                if (state.draftPrompt.isEmpty()) {
                                    Text(
                                        text = if (config.isConfigured) {
                                            t("Ask about a passage or concept…", "Pregunta sobre un pasaje o concepto…")
                                        } else {
                                            t("Configure OpenRouter to start chatting…", "Configura OpenRouter para empezar…")
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Ink.Muted.copy(alpha = 0.8f),
                                    )
                                }
                                inner()
                            }
                        },
                    )

                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (totalPages > 0) {
                            val attachActive = showAttachPicker || state.pendingAttachments.isNotEmpty()
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (showAttachPicker) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { showAttachPicker = !showAttachPicker }
                                    .padding(horizontal = 9.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Symbols.Attach,
                                    contentDescription = null,
                                    tint = if (attachActive) Ink.Accent else Ink.Muted,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (isEpub) t("Attach chapters", "Adjuntar capítulos") else t("Attach pages", "Adjuntar páginas"),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (attachActive) FontWeight.Medium else FontWeight.Normal,
                                    color = if (attachActive) Ink.Accent else Ink.Muted,
                                )
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        if (state.isRunning) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Ink.Error.copy(alpha = 0.18f))
                                    .border(0.75.dp, Ink.Error.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onStop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Symbols.Close, t("Stop generation", "Detener generación"), tint = Ink.Error, modifier = Modifier.size(16.dp))
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (canSend) Ink.Accent else Ink.Surface.copy(alpha = 0.7f))
                                    .then(
                                        if (!canSend) {
                                            Modifier.border(0.75.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                        } else Modifier,
                                    )
                                    .then(
                                        if (canSend) {
                                            Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onSend)
                                        } else if (!config.isConfigured) {
                                            Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onOpenSettings)
                                        } else {
                                            Modifier
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Symbols.Send,
                                    contentDescription = t("Send", "Enviar"),
                                    tint = if (canSend) Ink.OnAccent else Ink.Muted.copy(alpha = 0.5f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityRow(
    icon: ImageVector,
    text: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, tint = Ink.Accent.copy(alpha = 0.88f), modifier = Modifier.size(15.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            lineHeight = 16.sp,
            color = Ink.Text.copy(alpha = 0.84f),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ReaderAiToolTraceRow(trace: ReaderAiToolTrace) {
    var expanded by remember(trace.id) { mutableStateOf(false) }
    val isPython = trace.toolName == ReaderAiController.TOOL_RUN_PYTHON
    val isSearch = trace.toolName == ReaderAiController.TOOL_WEB_SEARCH

    val label = when {
        isPython -> "Python"
        isSearch && !trace.providerName.isNullOrBlank() -> t("Web search · ${trace.providerName}", "Búsqueda web · ${trace.providerName}")
        isSearch -> t("Web search", "Búsqueda web")
        else -> trace.toolName
    }
    val durationLabel = if (!trace.running && trace.durationMs > 0L) {
        if (trace.durationMs >= 1000L) "${"%.1f".format(trace.durationMs / 1000.0)}s" else "${trace.durationMs}ms"
    } else ""

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Ink.Raised.copy(alpha = 0.42f),
        border = BorderStroke(
            width = 0.75.dp,
            color = if (trace.isError) Ink.Error.copy(alpha = 0.5f) else Ink.Line.copy(alpha = 0.62f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (trace.isError) Ink.Error.copy(alpha = 0.14f)
                            else Ink.Accent.copy(alpha = 0.12f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (trace.running) {
                        CircularProgressIndicator(strokeWidth = 1.6.dp, color = Ink.Accent, modifier = Modifier.size(12.dp))
                    } else {
                        Icon(
                            imageVector = if (isPython) Symbols.Terminal else Symbols.Browse,
                            contentDescription = null,
                            tint = if (trace.isError) Ink.Error else Ink.Accent,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (trace.isError) Ink.Error else Ink.Text,
                    maxLines = 1,
                )
                if (trace.inputSummary.isNotBlank()) {
                    Text(
                        text = trace.inputSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (durationLabel.isNotEmpty()) {
                    Text(durationLabel, style = MaterialTheme.typography.labelSmall, color = Ink.Muted.copy(alpha = 0.8f))
                }
                Icon(
                    imageVector = if (expanded) Symbols.Up else Symbols.Down,
                    contentDescription = null,
                    tint = Ink.Muted,
                    modifier = Modifier.size(13.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.45f), thickness = 0.5.dp)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        if (trace.inputDetail.isNotBlank()) {
                            Text(
                                text = if (isPython) t("Code", "Código") else t("Query", "Consulta"),
                                style = MaterialTheme.typography.labelSmall,
                                color = Ink.Muted,
                            )
                            Text(
                                text = trace.inputDetail.take(2000),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = if (isPython) FontFamily.Monospace else FontFamily.Default,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp,
                                ),
                                color = Ink.Text,
                            )
                        }
                        if (trace.outputDetail.isNotBlank()) {
                            Text(
                                text = t("Output", "Resultado"),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (trace.isError) Ink.Error else Ink.Muted,
                            )
                            Text(
                                text = trace.outputDetail.take(3000),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = if (isPython) FontFamily.Monospace else FontFamily.Default,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp,
                                ),
                                color = if (trace.isError) Ink.Error else Ink.Text.copy(alpha = 0.9f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorialTextInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onSubmit: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor = if (focused) Ink.Accent.copy(alpha = 0.65f) else Ink.Line.copy(alpha = 0.75f)
    Row(
        modifier = modifier
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(Ink.Background.copy(alpha = 0.58f))
            .border(if (focused) 1.dp else 0.75.dp, borderColor, RoundedCornerShape(11.dp))
            .padding(start = 12.dp, end = if (trailing != null) 4.dp else 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = visualTransformation,
            textStyle = MaterialTheme.typography.bodySmall.copy(
                color = Ink.Text,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            ),
            cursorBrush = SolidColor(Ink.Accent),
            keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Default),
            keyboardActions = KeyboardActions(onDone = { onSubmit?.invoke() }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { ev ->
                    if (onSubmit != null && ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter)) {
                        onSubmit()
                        true
                    } else false
                },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        trailing?.invoke()
    }
}
