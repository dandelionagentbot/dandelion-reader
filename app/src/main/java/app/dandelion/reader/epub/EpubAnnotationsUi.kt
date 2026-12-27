package app.dandelion.reader.epub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.DrawingCodec
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.DrawingPoint
import app.dandelion.reader.data.PdfDrawingEntity
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class EpubTextSelection(
    val sectionIndex: Int,
    val textKey: String,
    val start: Int,
    val end: Int,
    val text: String,
)

object EpubSelectionMath {
    fun wordBoundsAt(raw: String, rawOffset: Int): IntRange? {
        if (raw.isEmpty()) return null
        val idx = rawOffset.coerceIn(0, raw.lastIndex)
        var pivot = idx
        if (raw[pivot].isWhitespace()) {
            val left = (pivot - 1).takeIf { it >= 0 && !raw[it].isWhitespace() }
            val right = (pivot + 1).takeIf { it <= raw.lastIndex && !raw[it].isWhitespace() }
            pivot = left ?: right ?: return null
        }
        var start = pivot
        while (start > 0 && isWordChar(raw[start - 1])) start--
        var end = pivot
        while (end < raw.lastIndex && isWordChar(raw[end + 1])) end++
        return start..end
    }

    fun rangeBetween(raw: String, anchorOffset: Int, currentOffset: Int): IntRange? {
        if (raw.isEmpty()) return null
        val aWord = wordBoundsAt(raw, anchorOffset)
        val bWord = wordBoundsAt(raw, currentOffset)
        val lo = min(aWord?.first ?: anchorOffset.coerceIn(0, raw.lastIndex), bWord?.first ?: currentOffset.coerceIn(0, raw.lastIndex))
        val hi = max(aWord?.last ?: anchorOffset.coerceIn(0, raw.lastIndex), bWord?.last ?: currentOffset.coerceIn(0, raw.lastIndex))
        return if (lo <= hi) lo..hi else null
    }

    private fun isWordChar(ch: Char): Boolean =
        ch.isLetterOrDigit() || ch == '\'' || ch == '\u2019' || ch == '-'
}

/**
 * Shared drawing canvas overlay for EPUB pages (Android & Desktop).
 * Displays saved drawings for the current section/page slice, and captures pen/eraser strokes
 * only when [drawingMode] is active.
 */
@Composable
fun EpubDrawingOverlay(
    drawings: List<PdfDrawingEntity>,
    sectionIndex: Int,
    sectionFraction: Float,
    pageFractionTolerance: Float,
    darkPage: Boolean,
    drawingMode: Boolean,
    eraserActive: Boolean,
    penColorArgb: Int,
    penStrokeWidth: Float,
    onStrokeFinished: (List<DrawingPoint>) -> Unit,
    onEraseStroke: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleDrawings = remember(drawings, sectionIndex, sectionFraction, pageFractionTolerance) {
        drawings.filter { dr ->
            dr.page == sectionIndex &&
                (pageFractionTolerance >= 0.99f || abs(dr.anchorFraction - sectionFraction) <= pageFractionTolerance)
        }.mapNotNull { dr ->
            val pts = DrawingCodec.decodePoints(dr.pointsJson)
            if (pts.isEmpty()) null else dr to pts
        }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var activePoints by remember { mutableStateOf<List<DrawingPoint>>(emptyList()) }
    val erasedThisDrag = remember { HashSet<String>() }
    val latestEraser by rememberUpdatedState(eraserActive)
    val latestVisible by rememberUpdatedState(visibleDrawings)
    val latestOnFinished by rememberUpdatedState(onStrokeFinished)
    val latestOnErase by rememberUpdatedState(onEraseStroke)

    fun toNormalized(pos: Offset): DrawingPoint? {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
        return DrawingPoint(
            x = (pos.x / canvasSize.width.toFloat()).coerceIn(0f, 1f),
            y = (pos.y / canvasSize.height.toFloat()).coerceIn(0f, 1f),
        )
    }

    fun tryErase(pos: Offset) {
        val pt = toNormalized(pos) ?: return
        val w = canvasSize.width.toFloat().coerceAtLeast(1f)
        val radiusNorm = (20f / w).coerceAtLeast(0.018f)
        for (i in latestVisible.lastIndex downTo 0) {
            val (entity, pts) = latestVisible[i]
            if (entity.id in erasedThisDrag) continue
            val r = max(radiusNorm, DrawingColors.sanitizeStrokeWidth(entity.strokeWidth) * 1.6f)
            if (DrawingCodec.hitsStroke(pts, pt.x, pt.y, r)) {
                erasedThisDrag += entity.id
                latestOnErase(entity.id)
            }
        }
    }

    val interactiveMod = if (drawingMode) {
        Modifier
            .pointerInput(sectionIndex, sectionFraction) {
                detectTapGestures { pos ->
                    if (latestEraser) {
                        erasedThisDrag.clear()
                        tryErase(pos)
                        erasedThisDrag.clear()
                    } else {
                        toNormalized(pos)?.let { latestOnFinished(listOf(it)) }
                    }
                }
            }
            .pointerInput(sectionIndex, sectionFraction) {
                detectDragGestures(
                    onDragStart = { start ->
                        erasedThisDrag.clear()
                        if (latestEraser) {
                            tryErase(start)
                        } else {
                            toNormalized(start)?.let { activePoints = listOf(it) }
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        if (latestEraser) {
                            tryErase(change.position)
                        } else {
                            val pt = toNormalized(change.position) ?: return@detectDragGestures
                            val last = activePoints.lastOrNull()
                            if (last == null || hypot(pt.x - last.x, pt.y - last.y) >= 0.0012f) {
                                activePoints = activePoints + pt
                            }
                        }
                    },
                    onDragEnd = {
                        if (!latestEraser && activePoints.isNotEmpty()) {
                            val committed = activePoints
                            activePoints = emptyList()
                            latestOnFinished(committed)
                        } else {
                            activePoints = emptyList()
                        }
                        erasedThisDrag.clear()
                    },
                    onDragCancel = {
                        activePoints = emptyList()
                        erasedThisDrag.clear()
                    },
                )
            }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .onSizeChanged { canvasSize = it }
            .then(interactiveMod),
    ) {
        fun drawStroke(points: List<DrawingPoint>, argb: Int, widthNorm: Float) {
            if (points.isEmpty()) return
            val strokePx = (DrawingColors.sanitizeStrokeWidth(widthNorm) * size.width).coerceAtLeast(1.6f)
            val color = Color(DrawingColors.displayColorForTheme(argb, darkPage))
            if (points.size == 1) {
                drawCircle(
                    color = color,
                    radius = strokePx * 0.55f,
                    center = Offset(points[0].x * size.width, points[0].y * size.height),
                )
                return
            }
            val path = Path()
            var px = points[0].x * size.width
            var py = points[0].y * size.height
            path.moveTo(px, py)
            for (i in 1 until points.size) {
                val cx = points[i].x * size.width
                val cy = points[i].y * size.height
                path.quadraticTo(px, py, (px + cx) * 0.5f, (py + cy) * 0.5f)
                px = cx
                py = cy
            }
            path.lineTo(px, py)
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        for ((entity, pts) in visibleDrawings) {
            drawStroke(pts, entity.colorArgb, entity.strokeWidth)
        }
        if (activePoints.isNotEmpty()) {
            drawStroke(activePoints, penColorArgb, penStrokeWidth)
        }
    }
}

/**
 * Shared editorial selection action bar for EPUB text selection (Highlight, Comment, Translate, Copy, Close | AI).
 */
@Composable
fun EpubSelectionActionBar(
    selectedText: String,
    highlightColorArgb: Int,
    onHighlight: () -> Unit,
    onHighlightWithComment: () -> Unit,
    onTranslate: () -> Unit,
    onCopy: () -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Ink.Surface.copy(alpha = 0.97f),
        border = BorderStroke(0.75.dp, Ink.Line),
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (!compact) {
                Text(
                    text = selectedText.take(36) + if (selectedText.length > 36) "…" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            TextButton(
                onClick = onHighlight,
                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Box(
                    Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(Color(PdfHighlightColors.sanitizeColor(highlightColorArgb)))
                        .border(0.75.dp, Ink.Text.copy(alpha = 0.45f), CircleShape),
                )
                Spacer(Modifier.width(5.dp))
                Text(t("Highlight", "Resaltar"), color = Ink.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            IconButton(onClick = onHighlightWithComment, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Comment, t("Highlight and add comment", "Resaltar y añadir comentario"), Modifier.size(15.dp), tint = Ink.Accent)
            }
            IconButton(onClick = onTranslate, modifier = Modifier.size(32.dp)) {
                Icon(Symbols.Translate, t("Translate", "Traducir"), Modifier.size(16.dp), tint = Ink.Accent)
            }
            TextButton(
                onClick = onCopy,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Icon(Symbols.Copy, null, Modifier.size(14.dp), tint = Ink.Accent)
                Spacer(Modifier.width(4.dp))
                Text(t("Copy", "Copiar"), color = Ink.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                Icon(Symbols.Close, t("Clear selection", "Quitar selección"), Modifier.size(15.dp), tint = Ink.Muted)
            }
            Box(Modifier.padding(horizontal = 2.dp).width(0.75.dp).height(18.dp).background(Ink.Line.copy(alpha = 0.7f)))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onAskAi)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Symbols.Sparkle, t("Ask AI", "Preguntar IA"), Modifier.size(14.dp), tint = Ink.Accent)
                Text(
                    if (compact) t("AI", "IA") else t("Ask AI", "Preguntar IA"),
                    color = Ink.Accent,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Shared editorial bar when tapping an existing saved EPUB highlight (recolor, comment, copy, delete).
 */
@Composable
fun EpubHighlightActionBar(
    highlight: PdfHighlightEntity,
    activePaletteColor: Int,
    onRecolor: (Int) -> Unit,
    onEditComment: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleanHighlightColor = PdfHighlightColors.sanitizeColor(highlight.colorArgb)
    val cleanPaletteColor = PdfHighlightColors.sanitizeColor(activePaletteColor)
    val swatchColors = remember(cleanPaletteColor) {
        val base = PdfHighlightColors.PRESETS.map { it.argb }
        if (cleanPaletteColor in base) base else listOf(cleanPaletteColor) + base.take(5)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Ink.Surface.copy(alpha = 0.97f),
        border = BorderStroke(0.75.dp, Ink.Line),
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            swatchColors.forEach { argb ->
                val active = argb == cleanHighlightColor
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            if (active) 2.dp else 0.8.dp,
                            if (active) Ink.Text else Color.Black.copy(alpha = 0.25f),
                            CircleShape,
                        )
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { onRecolor(argb) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) {
                        Icon(Symbols.Check, null, Modifier.size(11.dp), tint = Color(0xFF121416))
                    }
                }
            }
            IconButton(onClick = onEditComment, modifier = Modifier.size(30.dp)) {
                Icon(
                    Symbols.Comment,
                    if (highlight.comment.isNotBlank()) t("Edit comment", "Editar comentario") else t("Add comment", "Añadir comentario"),
                    Modifier.size(15.dp),
                    tint = if (highlight.comment.isNotBlank()) Ink.Accent else Ink.Text,
                )
            }
            if (highlight.text.isNotBlank()) {
                IconButton(onClick = onCopy, modifier = Modifier.size(30.dp)) {
                    Icon(Symbols.Copy, t("Copy", "Copiar"), Modifier.size(15.dp), tint = Ink.Accent)
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                Icon(Symbols.Delete, t("Remove highlight", "Eliminar resaltado"), Modifier.size(15.dp), tint = Ink.Error)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Symbols.Close, t("Close", "Cerrar"), Modifier.size(14.dp), tint = Ink.Muted)
            }
        }
    }
}
