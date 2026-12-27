package app.dandelion.reader.translate

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import kotlinx.coroutines.delay

/**
 * Quiet, editorial Google-Translate-style translator panel shared by Android and Desktop:
 * - Language selector row directly above the two boxes (Source ▾ | ⇄ | Target ▾)
 * - Side-by-side split container: editable input box on the left, live translated output on the right
 * - Zero decorative pills or extra chrome clutter.
 */
@Composable
fun TranslationPanel(
    initialText: String,
    sourceLang: String,
    targetLang: String,
    onSourceLangChange: (String) -> Unit,
    onTargetLangChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    minBoxHeight: Dp = 176.dp,
    maxBoxHeight: Dp = 320.dp,
    client: TranslationClient = TranslationClient.shared,
    initialTranslatedOverride: String? = null,
    initialDetectedLangOverride: String? = null,
    onCopied: (() -> Unit)? = null,
) {
    val lang = LocalAppLanguage.current
    val clipboard = LocalClipboardManager.current
    val resolvedSource = remember(sourceLang) { TranslationLanguages.normalizeSource(sourceLang) }
    val resolvedTarget = remember(targetLang, lang) { TranslationLanguages.normalizeTarget(targetLang, lang) }

    var inputText by remember(initialText) { mutableStateOf(initialText) }
    var translatedText by remember(initialText, initialTranslatedOverride) {
        mutableStateOf(initialTranslatedOverride.orEmpty())
    }
    var detectedLangCode by remember(initialText, initialDetectedLangOverride) {
        mutableStateOf(initialDetectedLangOverride)
    }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableStateOf(0) }
    var copiedJustNow by remember { mutableStateOf(false) }

    LaunchedEffect(copiedJustNow) {
        if (copiedJustNow) {
            delay(1500L)
            copiedJustNow = false
        }
    }

    LaunchedEffect(inputText, resolvedSource, resolvedTarget, retryTick) {
        if (initialTranslatedOverride != null && inputText == initialText && retryTick == 0) {
            loading = false
            errorMessage = null
            return@LaunchedEffect
        }
        val trimmed = inputText.trim()
        if (trimmed.isEmpty()) {
            translatedText = ""
            detectedLangCode = null
            errorMessage = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        errorMessage = null
        // Debounce edits slightly while keeping initial open snappy.
        if (inputText != initialText) {
            delay(380L)
        }
        val res = client.translate(trimmed, resolvedSource, resolvedTarget)
        res.onSuccess { result ->
            translatedText = result.translatedText
            detectedLangCode = result.detectedSourceCode
            errorMessage = null
        }.onFailure { err ->
            errorMessage = err.message ?: tr(
                "Translation failed. Check your connection.",
                "Error al traducir. Comprueba tu conexión.",
                lang,
            )
        }
        loading = false
    }

    val effectiveDetected = remember(resolvedSource, detectedLangCode) {
        if (resolvedSource == TranslationLanguages.AUTO_CODE) TranslationLanguages.findByCode(detectedLangCode)
        else null
    }
    val canSwap = resolvedSource != TranslationLanguages.AUTO_CODE || effectiveDetected != null

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Minimal header row: icon + title + close button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Symbols.Translate, contentDescription = null, tint = Ink.Accent, modifier = Modifier.size(18.dp))
            Text(
                text = t("Translate", "Traducir"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink.Text,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                Icon(Symbols.Close, t("Close", "Cerrar"), tint = Ink.Muted, modifier = Modifier.size(16.dp))
            }
        }

        // Unified Google-Translate-style split card: Language selector row on top, two boxes side by side below.
        Surface(
            color = Ink.Background.copy(alpha = 0.55f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.75.dp, Ink.Line),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                // Language selector bar above the two boxes
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Ink.Raised.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LanguageDropdownButton(
                        selectedCode = resolvedSource,
                        detectedLanguage = effectiveDetected,
                        languages = TranslationLanguages.SOURCES,
                        appLanguage = lang,
                        onSelect = { code ->
                            if (code == resolvedTarget && resolvedSource != TranslationLanguages.AUTO_CODE) {
                                onTargetLangChange(resolvedSource)
                            }
                            onSourceLangChange(code)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            val nextTarget = if (resolvedSource == TranslationLanguages.AUTO_CODE) {
                                effectiveDetected?.code ?: return@IconButton
                            } else {
                                resolvedSource
                            }
                            onSourceLangChange(resolvedTarget)
                            onTargetLangChange(nextTarget)
                            if (translatedText.isNotBlank()) {
                                inputText = translatedText
                            }
                        },
                        enabled = canSwap,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Symbols.Swap,
                            contentDescription = t("Swap languages", "Intercambiar idiomas"),
                            tint = if (canSwap) Ink.Accent else Ink.Muted.copy(alpha = 0.4f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    LanguageDropdownButton(
                        selectedCode = resolvedTarget,
                        detectedLanguage = null,
                        languages = TranslationLanguages.TARGETS,
                        appLanguage = lang,
                        onSelect = { code ->
                            if (code == resolvedSource) {
                                onSourceLangChange(resolvedTarget)
                            }
                            onTargetLangChange(code)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Subtle loading progress hairline between selector bar and boxes
                if (loading) {
                    LinearProgressIndicator(
                        color = Ink.Accent,
                        trackColor = Ink.Line.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth().height(1.5.dp),
                    )
                } else {
                    HorizontalDivider(color = Ink.Line.copy(alpha = 0.7f), thickness = 0.75.dp)
                }

                // Side-by-side Input Box (left, editable) & Output Box (right, selectable)
                val panelHeight = minBoxHeight.coerceAtMost(maxBoxHeight)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(panelHeight),
                ) {
                    // Left: Editable Input Box
                    val inputScroll = rememberScrollState()
                    val inputPlaceholder = t("Enter text…", "Escribe texto…")
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 26.dp)
                                .verticalScroll(inputScroll),
                        ) {
                            BasicTextField(
                                value = inputText,
                                onValueChange = { if (it.length <= 12_000) inputText = it },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
                                cursorBrush = SolidColor(Ink.Accent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = (panelHeight - 44.dp).coerceAtLeast(80.dp))
                                    .semantics { contentDescription = inputPlaceholder },
                                decorationBox = { inner ->
                                    if (inputText.isEmpty()) {
                                        Text(
                                            text = inputPlaceholder,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Ink.Muted,
                                        )
                                    }
                                    inner()
                                },
                            )
                        }
                        if (inputText.isNotEmpty()) {
                            IconButton(
                                onClick = { inputText = "" },
                                modifier = Modifier.align(Alignment.BottomEnd).size(26.dp),
                            ) {
                                Icon(
                                    Symbols.Close,
                                    contentDescription = t("Clear text", "Borrar texto"),
                                    tint = Ink.Muted,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    VerticalDivider(
                        modifier = Modifier.fillMaxHeight(),
                        color = Ink.Line.copy(alpha = 0.7f),
                        thickness = 0.75.dp,
                    )

                    // Right: Output Box (selectable translated text)
                    val outputScroll = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(Ink.Raised.copy(alpha = 0.28f))
                            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 26.dp)
                                .verticalScroll(outputScroll),
                        ) {
                            when {
                                errorMessage != null -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = errorMessage!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Ink.Error,
                                        )
                                        Text(
                                            text = t("Retry", "Reintentar"),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Ink.Accent,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable { retryTick++ }
                                                .padding(vertical = 2.dp),
                                        )
                                    }
                                }
                                translatedText.isBlank() && loading -> {
                                    Text(
                                        text = t("Translating…", "Traduciendo…"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Ink.Muted,
                                    )
                                }
                                translatedText.isBlank() -> {
                                    Text(
                                        text = t("Translation", "Traducción"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Ink.Muted.copy(alpha = 0.75f),
                                    )
                                }
                                else -> {
                                    SelectionContainer {
                                        Text(
                                            text = translatedText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Ink.Text,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                        if (translatedText.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(translatedText))
                                    copiedJustNow = true
                                    onCopied?.invoke()
                                },
                                modifier = Modifier.align(Alignment.BottomEnd).size(26.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedJustNow) Symbols.Check else Symbols.Copy,
                                    contentDescription = t("Copy translation", "Copiar traducción"),
                                    tint = if (copiedJustNow) Ink.Accent else Ink.Muted,
                                    modifier = Modifier.size(14.dp),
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
private fun LanguageDropdownButton(
    selectedCode: String,
    detectedLanguage: TranslationLanguage?,
    languages: List<TranslationLanguage>,
    appLanguage: AppLanguage,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = remember(selectedCode) { TranslationLanguages.findByCode(selectedCode) ?: languages.first() }
    val label = remember(current, detectedLanguage, appLanguage) {
        if (current.code == TranslationLanguages.AUTO_CODE && detectedLanguage != null) {
            "${detectedLanguage.displayName(appLanguage)} (${tr("auto", "auto", appLanguage)})"
        } else {
            current.displayName(appLanguage)
        }
    }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable { expanded = true }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                Symbols.Down,
                contentDescription = null,
                tint = Ink.Muted,
                modifier = Modifier.size(13.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Ink.Raised,
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            languages.forEach { item ->
                val isSelected = item.code == selectedCode
                DropdownMenuItem(
                    text = {
                        Text(
                            text = item.displayName(appLanguage),
                            color = if (isSelected) Ink.Accent else Ink.Text,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    trailingIcon = if (isSelected) {
                        { Icon(Symbols.Check, null, tint = Ink.Accent, modifier = Modifier.size(15.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(item.code)
                    },
                )
            }
        }
    }
}
