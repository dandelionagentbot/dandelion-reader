package app.dandelion.reader.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.BookAnnotationSummary
import app.dandelion.reader.data.BookFormat
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr

/**
 * Shared clean, pill-free prompt asking whether to export or share a PDF/EPUB with
 * annotations (comments, highlights, and drawings) or as the raw unedited file.
 */
@Composable
fun ExportAnnotationsChoiceDialog(
    isShare: Boolean,
    format: BookFormat,
    bookTitle: String,
    summary: BookAnnotationSummary,
    onChooseWithAnnotations: () -> Unit,
    onChooseRawFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val lang = LocalAppLanguage.current
    val fmtLabel = format.name
    val title = if (isShare) {
        t("Share $fmtLabel", "Compartir $fmtLabel")
    } else {
        t("Export $fmtLabel", "Exportar $fmtLabel")
    }
    val summaryDetail = remember(summary, lang) {
        if (!summary.hasAny) {
            tr("Comments, highlights, and drawings", "Comentarios, resaltados y dibujos", lang)
        } else {
            buildList {
                if (summary.highlightCount > 0) {
                    add(
                        if (summary.highlightCount == 1) tr("1 highlight", "1 resaltado", lang)
                        else tr("${summary.highlightCount} highlights", "${summary.highlightCount} resaltados", lang),
                    )
                }
                if (summary.commentCount > 0) {
                    add(
                        if (summary.commentCount == 1) tr("1 comment", "1 comentario", lang)
                        else tr("${summary.commentCount} comments", "${summary.commentCount} comentarios", lang),
                    )
                }
                if (summary.drawingCount > 0) {
                    add(
                        if (summary.drawingCount == 1) tr("1 drawing", "1 dibujo", lang)
                        else tr("${summary.drawingCount} drawings", "${summary.drawingCount} dibujos", lang),
                    )
                }
            }.joinToString(" · ")
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ink.Surface,
        titleContentColor = Ink.Text,
        textContentColor = Ink.Text,
        shape = RoundedCornerShape(14.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                if (bookTitle.isNotBlank()) {
                    Text(
                        text = bookTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.6f), thickness = 0.5.dp)
                ExportOptionRow(
                    icon = Symbols.Draw,
                    title = t("With annotations", "Con anotaciones"),
                    subtitle = summaryDetail,
                    accent = true,
                    onClick = onChooseWithAnnotations,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.6f), thickness = 0.5.dp)
                ExportOptionRow(
                    icon = Symbols.File,
                    title = t("Raw unedited file", "Archivo original sin editar"),
                    subtitle = t("Original $fmtLabel without edits", "$fmtLabel original sin cambios"),
                    accent = false,
                    onClick = onChooseRawFile,
                )
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.6f), thickness = 0.5.dp)
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(t("Cancel", "Cancelar"), color = Ink.Muted)
            }
        },
    )
}

@Composable
private fun ExportOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    accent: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (accent) Ink.Accent else Ink.Muted,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = Ink.Text,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Symbols.Forward,
            contentDescription = null,
            tint = Ink.Muted.copy(alpha = 0.7f),
            modifier = Modifier.size(15.dp),
        )
    }
}

/**
 * Minimal, pill-free floating toolbar shown only while Drawing Mode is active.
 * Contains pen/eraser toggle, 3 visual stroke-size dots, quick color swatches, undo, and done.
 */
@Composable
fun ReaderDrawingBar(
    colorArgb: Int,
    strokeWidth: Float,
    eraserActive: Boolean,
    canUndo: Boolean,
    onSelectPen: () -> Unit,
    onSelectEraser: () -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectStrokeWidth: (Float) -> Unit,
    onUndo: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var swatchesOpen by remember { mutableStateOf(false) }
    val cleanColor = DrawingColors.sanitizeColor(colorArgb)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (swatchesOpen) {
            Surface(
                color = Ink.Surface.copy(alpha = 0.97f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.75.dp, Ink.Line),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DrawingColors.PRESETS.forEach { preset ->
                        val active = preset.argb == cleanColor
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(preset.argb))
                                .border(
                                    width = if (active) 2.dp else 0.8.dp,
                                    color = if (active) Ink.Text else Color.Black.copy(alpha = 0.28f),
                                    shape = CircleShape,
                                )
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    onSelectColor(preset.argb)
                                    onSelectPen()
                                    swatchesOpen = false
                                }
                                .semantics { selected = active },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (active) {
                                Icon(Symbols.Check, null, tint = Color.White, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                }
            }
        }

        Surface(
            color = Ink.Surface.copy(alpha = 0.97f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.75.dp, Ink.Line),
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Pen tool
                val penDesc = t("Pen", "Lápiz")
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (!eraserActive) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onSelectPen() }
                        .semantics { contentDescription = penDesc; selected = !eraserActive },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Symbols.Draw,
                        contentDescription = null,
                        tint = if (!eraserActive) Ink.Accent else Ink.Muted,
                        modifier = Modifier.size(18.dp),
                    )
                }

                // Active ink color dot (opens quick preset swatches)
                val colorDesc = t("Pen color", "Color del lápiz")
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (swatchesOpen) Ink.Raised else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { swatchesOpen = !swatchesOpen }
                        .semantics { contentDescription = colorDesc },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color(cleanColor))
                            .border(1.2.dp, Ink.Text.copy(alpha = 0.65f), CircleShape),
                    )
                }

                // 3 Stroke thickness dots
                val sizesDp = listOf(4.dp, 7.dp, 11.dp)
                DrawingColors.STROKE_PRESETS.forEachIndexed { idx, presetWidth ->
                    val active = kotlin.math.abs(strokeWidth - presetWidth) < 0.0009f && !eraserActive
                    val sizeDesc = when (idx) {
                        0 -> t("Thin stroke", "Trazo fino")
                        1 -> t("Medium stroke", "Trazo medio")
                        else -> t("Thick stroke", "Trazo grueso")
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) Ink.Raised else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable {
                                onSelectStrokeWidth(presetWidth)
                                onSelectPen()
                            }
                            .semantics { contentDescription = sizeDesc; selected = active },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(sizesDp[idx])
                                .clip(CircleShape)
                                .background(if (active) Ink.Accent else Ink.Muted),
                        )
                    }
                }

                Box(Modifier.padding(horizontal = 3.dp).width(0.75.dp).height(18.dp).background(Ink.Line))

                // Eraser tool
                val eraserDesc = t("Eraser", "Borrador")
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (eraserActive) Ink.Accent.copy(alpha = 0.16f) else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable {
                            swatchesOpen = false
                            onSelectEraser()
                        }
                        .semantics { contentDescription = eraserDesc; selected = eraserActive },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Symbols.Eraser,
                        contentDescription = null,
                        tint = if (eraserActive) Ink.Accent else Ink.Muted,
                        modifier = Modifier.size(18.dp),
                    )
                }

                // Undo last stroke
                IconButton(
                    onClick = onUndo,
                    enabled = canUndo,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Symbols.Undo,
                        contentDescription = t("Undo stroke", "Deshacer trazo"),
                        tint = if (canUndo) Ink.Text else Ink.Muted.copy(alpha = 0.35f),
                        modifier = Modifier.size(17.dp),
                    )
                }

                Box(Modifier.padding(horizontal = 3.dp).width(0.75.dp).height(18.dp).background(Ink.Line))

                // Done / exit draw mode
                IconButton(
                    onClick = onDone,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Symbols.Check,
                        contentDescription = t("Done drawing", "Terminar dibujo"),
                        tint = Ink.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
