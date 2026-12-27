package app.dandelion.reader.tts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Shared Read Aloud UI for both Android (bottom sheet) and Desktop (docked left sidebar).
 *
 * - When Supertonic 3 has not been downloaded yet, presents an optional one-time download card
 *   with live progress and cancel/retry controls.
 * - When installed, provides playback transport controls, live spoken-sentence preview,
 *   Auto / English / Spanish language tray (matching AppLanguagePicker styling), speed slider,
 *   all 10 Supertonic 3 voices, and a Delete voice pack option.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadAloudPanel(
    state: ReadAloudState,
    isEpub: Boolean,
    currentVisiblePageOrSection: Int,
    totalPagesOrSections: Int,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModel: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSelectVoice: (SupertonicVoice) -> Unit,
    onSelectLanguage: (TtsLanguageMode) -> Unit,
    onSpeedChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val appLang = LocalAppLanguage.current
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 16.dp),
    ) {
        when (val m = state.modelState) {
            is TtsModelDownloadState.NotInstalled,
            is TtsModelDownloadState.Downloading,
            is TtsModelDownloadState.Failed,
            -> {
                ReadAloudDownloadCard(
                    modelState = m,
                    compact = compact,
                    onDownload = onStartDownload,
                    onCancel = onCancelDownload,
                )
            }

            is TtsModelDownloadState.Installed -> {
                // 1. Now Reading card (current sentence + page/chapter progress + live status)
                val locationLabel = if (isEpub) {
                    t(
                        "Chapter ${(if (state.isActive) state.currentPageOrSection else currentVisiblePageOrSection) + 1} / ${totalPagesOrSections.coerceAtLeast(1)}",
                        "Capítulo ${(if (state.isActive) state.currentPageOrSection else currentVisiblePageOrSection) + 1} / ${totalPagesOrSections.coerceAtLeast(1)}",
                    )
                } else {
                    t(
                        "Page ${(if (state.isActive) state.currentPageOrSection else currentVisiblePageOrSection) + 1} / ${totalPagesOrSections.coerceAtLeast(1)}",
                        "Página ${(if (state.isActive) state.currentPageOrSection else currentVisiblePageOrSection) + 1} / ${totalPagesOrSections.coerceAtLeast(1)}",
                    )
                }
                val statusLabel = when (state.status) {
                    ReadAloudStatus.IDLE -> t("Ready", "Listo")
                    ReadAloudStatus.LOADING_ENGINE -> t("Loading voice engine…", "Cargando motor de voz…")
                    ReadAloudStatus.SYNTHESIZING -> t("Synthesizing…", "Sintetizando…")
                    ReadAloudStatus.PLAYING -> t("Speaking", "Leyendo")
                    ReadAloudStatus.PAUSED -> t("Paused", "En pausa")
                    ReadAloudStatus.ERROR -> t("Error", "Error")
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Ink.Raised)
                        .padding(if (compact) 12.dp else 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when (state.status) {
                                            ReadAloudStatus.PLAYING -> Ink.Accent
                                            ReadAloudStatus.SYNTHESIZING, ReadAloudStatus.LOADING_ENGINE -> Ink.Warm
                                            ReadAloudStatus.ERROR -> Ink.Error
                                            else -> Ink.Muted.copy(alpha = 0.55f)
                                        },
                                    ),
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.status == ReadAloudStatus.PLAYING) Ink.Accent else Ink.Muted,
                            )
                        }
                        Text(
                            text = locationLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted,
                        )
                    }

                    val sentencePreview = state.errorMessage
                        ?: state.currentSentenceText.takeIf { it.isNotBlank() }
                        ?: t(
                            "Press Play to read aloud from the current ${if (isEpub) "chapter" else "page"} (supports English, Spanish, and LaTeX math).",
                            "Pulsa Reproducir para leer en voz alta desde ${if (isEpub) "el capítulo actual" else "la página actual"} (inglés, español y fórmulas LaTeX).",
                        )

                    Text(
                        text = sentencePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.errorMessage != null) Ink.Error else Ink.Text,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp,
                    )

                    if (state.status == ReadAloudStatus.LOADING_ENGINE || state.status == ReadAloudStatus.SYNTHESIZING) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.5.dp).clip(CircleShape),
                            color = Ink.Accent,
                            trackColor = Ink.Line.copy(alpha = 0.45f),
                        )
                    }
                }

                // 2. Transport controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onSkipPrevious,
                        enabled = state.isActive,
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            Symbols.SkipPrevious,
                            contentDescription = t("Previous sentence", "Frase anterior"),
                            tint = if (state.isActive) Ink.Text else Ink.Muted.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    val isBusy = state.status == ReadAloudStatus.LOADING_ENGINE || state.status == ReadAloudStatus.SYNTHESIZING
                    val isPlaying = state.status == ReadAloudStatus.PLAYING || isBusy
                    Surface(
                        onClick = onTogglePlayPause,
                        shape = CircleShape,
                        color = Ink.Accent,
                        modifier = Modifier
                            .size(if (compact) 46.dp else 52.dp)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Symbols.Pause else Symbols.Play,
                                contentDescription = if (isPlaying) t("Pause", "Pausar") else t("Play", "Reproducir"),
                                tint = Ink.OnAccent,
                                modifier = Modifier.size(if (compact) 20.dp else 22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    IconButton(
                        onClick = onSkipNext,
                        enabled = state.isActive,
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            Symbols.SkipNext,
                            contentDescription = t("Next sentence", "Siguiente frase"),
                            tint = if (state.isActive) Ink.Text else Ink.Muted.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = onStop,
                        enabled = state.isActive,
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            Symbols.Stop,
                            contentDescription = t("Stop reading", "Detener lectura"),
                            tint = if (state.isActive) Ink.Muted else Ink.Muted.copy(alpha = 0.35f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // 3. Language selector (borderless tray matching AppLanguagePicker)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            t("Language", "Idioma"),
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (state.languageMode == TtsLanguageMode.AUTO) {
                            val detectedName = if (state.detectedLanguage == "es") t("Spanish", "Español") else t("English", "Inglés")
                            Text(
                                t("Detected: $detectedName", "Detectado: $detectedName"),
                                color = Ink.Accent,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Ink.Raised, RoundedCornerShape(if (compact) 10.dp else 12.dp))
                            .padding(if (compact) 3.dp else 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
                    ) {
                        TtsLanguageMode.entries.forEach { langMode ->
                            val active = langMode == state.languageMode
                            Surface(
                                onClick = { onSelectLanguage(langMode) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = if (compact) 34.dp else 40.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .semantics { selected = active },
                                shape = RoundedCornerShape(if (compact) 7.dp else 9.dp),
                                color = if (active) Ink.Accent.copy(alpha = 0.15f) else Color.Transparent,
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = langMode.localizedLabel(appLang),
                                        style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                                        color = if (active) Ink.Accent else Ink.Muted,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Reading speed
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(t("Speed", "Velocidad"), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = String.format(Locale.US, "%.2f×", state.speed),
                            color = Ink.Accent,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { onSpeedChange(1.10f) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    Slider(
                        value = state.speed,
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            onSpeedChange(snapped.coerceIn(0.80f, 1.60f))
                        },
                        valueRange = 0.80f..1.60f,
                        thumb = {
                            Box(
                                Modifier
                                    .size(if (compact) 11.dp else 13.dp)
                                    .clip(CircleShape)
                                    .background(Ink.Accent),
                            )
                        },
                        track = {
                            val frac = ((state.speed - 0.80f) / 0.80f).coerceIn(0f, 1f)
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(Ink.Line.copy(alpha = 0.7f)),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(frac)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(Ink.Accent),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(if (compact) 22.dp else 32.dp),
                    )
                }

                // 5. Voice selector (all 10 Supertonic 3 voices, borderless tray matching AppThemePicker)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        t("Voice (Supertonic 3)", "Voz (Supertonic 3)"),
                        color = Ink.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val voiceRows = remember { SupertonicVoice.entries.chunked(2) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Ink.Raised, RoundedCornerShape(if (compact) 10.dp else 12.dp))
                            .padding(if (compact) 3.dp else 4.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
                    ) {
                        voiceRows.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
                            ) {
                                pair.forEach { voice ->
                                    val active = voice == state.voice
                                    Surface(
                                        onClick = { onSelectVoice(voice) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .semantics { selected = active },
                                        shape = RoundedCornerShape(if (compact) 7.dp else 9.dp),
                                        color = if (active) Ink.Accent.copy(alpha = 0.15f) else Color.Transparent,
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(
                                                horizontal = if (compact) 8.dp else 10.dp,
                                                vertical = if (compact) 7.dp else 9.dp,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Text(
                                                    text = voice.id,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (active) Ink.Accent else Ink.Muted,
                                                )
                                                Text(
                                                    text = voice.localizedName(appLang),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = if (active) Ink.Accent else Ink.Text,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = voice.localizedSubtitle(appLang),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                                color = Ink.Muted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. Local storage & delete voice pack footer
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.4f), thickness = 0.5.dp)
                if (!confirmDelete) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = t(
                                "Offline pack · ${SupertonicModelManager.formatBytesMb(m.totalBytes)}",
                                "Paquete sin conexión · ${SupertonicModelManager.formatBytesMb(m.totalBytes)}",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Muted,
                        )
                        TextButton(
                            onClick = { confirmDelete = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(t("Remove", "Eliminar"), color = Ink.Error, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = t("Remove voice engine?", "¿Eliminar motor de voz?"),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Text,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { confirmDelete = false }) {
                            Text(t("Cancel", "Cancelar"), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(
                            onClick = {
                                confirmDelete = false
                                onDeleteModel()
                            },
                        ) {
                            Text(t("Delete", "Borrar"), color = Ink.Error, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadAloudDownloadCard(
    modelState: TtsModelDownloadState,
    compact: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val sizeStr = SupertonicModelManager.formatBytesMb(SupertonicModelManifest.TOTAL_BYTES)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Raised)
            .padding(if (compact) 14.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Ink.Accent.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Symbols.ReadAloud,
                    contentDescription = null,
                    tint = Ink.Accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = t("Supertonic 3 Voice Engine", "Motor de voz Supertonic 3"),
                    style = MaterialTheme.typography.titleSmall,
                    color = Ink.Text,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = t(
                        "Optional download · $sizeStr · 100% offline",
                        "Descarga opcional · $sizeStr · 100% sin conexión",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                )
            }
        }

        Text(
            text = t(
                "Download the lightweight Supertonic 3 neural voice pack to read PDFs, EPUBs, and LaTeX math aloud with 10 natural voices in English and Spanish. Files stay locally on your device and can be removed anytime.",
                "Descarga el paquete ligero de voz neuronal Supertonic 3 para leer PDFs, EPUBs y fórmulas LaTeX en voz alta con 10 voces naturales en español e inglés. Los archivos se guardan localmente y puedes eliminarlos cuando quieras.",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Muted,
            lineHeight = 18.sp,
        )

        when (modelState) {
            is TtsModelDownloadState.Downloading -> {
                val pct = (modelState.progress * 100f).roundToInt().coerceIn(0, 100)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${SupertonicModelManager.formatBytesMb(modelState.downloadedBytes)} / ${SupertonicModelManager.formatBytesMb(modelState.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Text,
                        )
                        Text(
                            text = "$pct% · ${modelState.completedFiles}/${modelState.totalFiles}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Ink.Accent,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { modelState.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = Ink.Accent,
                        trackColor = Ink.Line.copy(alpha = 0.5f),
                    )
                    Text(
                        text = modelState.currentFileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(t("Cancel download", "Cancelar descarga"), color = Ink.Muted)
                }
            }

            is TtsModelDownloadState.Failed -> {
                Text(
                    text = modelState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Error,
                )
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                ) {
                    Icon(Symbols.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t("Retry download", "Reintentar descarga"))
                }
            }

            else -> {
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Accent, contentColor = Ink.OnAccent),
                ) {
                    Icon(Symbols.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (compact) {
                            t("Download ($sizeStr)", "Descargar ($sizeStr)")
                        } else {
                            t("Download voice engine ($sizeStr)", "Descargar motor de voz ($sizeStr)")
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
