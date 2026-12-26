package app.dandelion.reader.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t

/**
 * Shared PDF Highlighter Color picker with 6 curated presets and a live HSV color palette
 * (2D saturation/brightness square + full-spectrum hue bar). Works identically on Android & Desktop.
 */
@Composable
fun HighlighterColorPicker(
    selectedArgb: Int,
    onColorSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    paletteHeight: Dp = 112.dp,
    compact: Boolean = false,
) {
    val cleanArgb = PdfHighlightColors.sanitizeColor(selectedArgb)
    val initialHsv = remember(cleanArgb) { PdfHighlightColors.argbToHsv(cleanArgb) }
    var hue by remember { mutableStateOf(initialHsv.first) }
    var saturation by remember { mutableStateOf(initialHsv.second) }
    var value by remember { mutableStateOf(initialHsv.third) }
    val latestOnSelected by rememberUpdatedState(onColorSelected)

    LaunchedEffect(cleanArgb) {
        val currentFromHsv = PdfHighlightColors.hsvToArgb(hue, saturation, value)
        if (currentFromHsv != cleanArgb) {
            val (nh, ns, nv) = PdfHighlightColors.argbToHsv(cleanArgb)
            if (ns > 0.01f) hue = nh
            saturation = ns
            value = nv
        }
    }

    val activeColor = Color(cleanArgb)
    val hexText = remember(cleanArgb) { PdfHighlightColors.toHexRgb(cleanArgb) }
    val lang = LocalAppLanguage.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Ink.Raised.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
            .border(0.5.dp, Ink.Line.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(if (compact) 10.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        // Preview strip: live marker preview on sample text + hex badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                color = Color(0xFFF7F6F1),
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(0.5.dp, Ink.Line.copy(alpha = 0.5f)),
            ) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .background(Color(PdfHighlightColors.multiplyTintArgb(cleanArgb, 0.46f)), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = t("Highlighted text", "Texto resaltado"),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF16181A),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(activeColor)
                        .border(0.75.dp, Ink.Line, CircleShape),
                )
                Text(
                    text = hexText,
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.Muted,
                )
            }
        }

        // 6 preset highlight colors
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PdfHighlightColors.PRESETS.forEach { preset ->
                val isSelected = preset.argb == cleanArgb
                val presetName = if (lang == AppLanguage.SPANISH_ES) preset.nameEs else preset.nameEn
                Box(
                    modifier = Modifier
                        .size(if (compact) 28.dp else 34.dp)
                        .clip(CircleShape)
                        .background(Color(preset.argb))
                        .border(
                            width = if (isSelected) 2.2.dp else 1.dp,
                            color = if (isSelected) Ink.Text else Color.Black.copy(alpha = 0.22f),
                            shape = CircleShape,
                        )
                        .clickable {
                            val (nh, ns, nv) = PdfHighlightColors.argbToHsv(preset.argb)
                            hue = nh
                            saturation = ns
                            value = nv
                            latestOnSelected(preset.argb)
                        }
                        .semantics {
                            contentDescription = presetName
                            selected = isSelected
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Symbols.Check,
                            contentDescription = null,
                            tint = Color(0xFF121416),
                            modifier = Modifier.size(if (compact) 14.dp else 16.dp),
                        )
                    }
                }
            }
        }

        // Interactive 2D Saturation / Brightness palette
        var svSize by remember { mutableStateOf(IntSize.Zero) }
        val pureHueColor = remember(hue) { Color(PdfHighlightColors.hsvToArgb(hue, 1f, 1f)) }
        val svDesc = t("Color saturation and brightness palette", "Paleta de saturación y brillo de color")

        fun updateSv(offset: Offset) {
            val w = svSize.width.toFloat().coerceAtLeast(1f)
            val h = svSize.height.toFloat().coerceAtLeast(1f)
            val nextS = (offset.x / w).coerceIn(0f, 1f)
            val nextV = (1f - offset.y / h).coerceIn(0f, 1f)
            saturation = nextS
            value = nextV
            latestOnSelected(PdfHighlightColors.hsvToArgb(hue, nextS, nextV))
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(paletteHeight)
                .clip(RoundedCornerShape(10.dp))
                .border(0.75.dp, Ink.Line.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                .onSizeChanged { svSize = it }
                .pointerInput(Unit) {
                    detectTapGestures { offset -> updateSv(offset) }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset -> updateSv(offset) },
                        onDrag = { change, _ ->
                            change.consume()
                            updateSv(change.position)
                        },
                    )
                }
                .semantics { contentDescription = svDesc },
        ) {
            drawRect(brush = Brush.horizontalGradient(listOf(Color.White, pureHueColor)))
            drawRect(brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            val radius = 7.dp.toPx()
            val inset = radius + 2.dp.toPx()
            val cx = (saturation * size.width).coerceIn(
                inset.coerceAtMost(size.width / 2f),
                (size.width - inset).coerceAtLeast(size.width / 2f),
            )
            val cy = ((1f - value) * size.height).coerceIn(
                inset.coerceAtMost(size.height / 2f),
                (size.height - inset).coerceAtLeast(size.height / 2f),
            )
            drawCircle(color = activeColor, radius = radius, center = Offset(cx, cy))
            drawCircle(color = Color.White, radius = radius, center = Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
            drawCircle(color = Color.Black.copy(alpha = 0.45f), radius = radius + 1.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 1.dp.toPx()))
        }

        // Full-spectrum Hue slider
        var hueSize by remember { mutableStateOf(IntSize.Zero) }
        val hueDesc = t("Hue spectrum slider", "Selector de tono")
        val rainbow = remember {
            listOf(
                Color(0xFFFF0000),
                Color(0xFFFFFF00),
                Color(0xFF00FF00),
                Color(0xFF00FFFF),
                Color(0xFF0000FF),
                Color(0xFFFF00FF),
                Color(0xFFFF0000),
            )
        }

        fun updateHue(xPx: Float) {
            val w = hueSize.width.toFloat().coerceAtLeast(1f)
            val nextH = ((xPx / w).coerceIn(0f, 1f) * 360f).coerceIn(0f, 359.9f)
            hue = nextH
            // If user slides hue while on pure white/gray, gently boost saturation so color responds immediately.
            val effectiveS = if (saturation < 0.08f) 0.75f.also { saturation = it } else saturation
            val effectiveV = if (value < 0.15f) 0.95f.also { value = it } else value
            latestOnSelected(PdfHighlightColors.hsvToArgb(nextH, effectiveS, effectiveV))
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .onSizeChanged { hueSize = it }
                .pointerInput(Unit) {
                    detectTapGestures { offset -> updateHue(offset.x) }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset -> updateHue(offset.x) },
                        onDrag = { change, _ ->
                            change.consume()
                            updateHue(change.position.x)
                        },
                    )
                }
                .semantics { contentDescription = hueDesc },
        ) {
            val barHeight = 12.dp.toPx()
            val barTop = (size.height - barHeight) / 2f
            val corner = barHeight / 2f
            drawRoundRect(
                brush = Brush.horizontalGradient(rainbow),
                topLeft = Offset(0f, barTop),
                size = androidx.compose.ui.geometry.Size(size.width, barHeight),
                cornerRadius = CornerRadius(corner, corner),
            )
            val thumbR = 8.5.dp.toPx()
            val thumbX = ((hue / 360f).coerceIn(0f, 1f) * (size.width - thumbR * 2f) + thumbR).coerceIn(thumbR, size.width - thumbR)
            val thumbY = size.height / 2f
            drawCircle(color = pureHueColor, radius = thumbR, center = Offset(thumbX, thumbY))
            drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, thumbY), style = Stroke(width = 2.dp.toPx()))
            drawCircle(color = Color.Black.copy(alpha = 0.4f), radius = thumbR + 0.8.dp.toPx(), center = Offset(thumbX, thumbY), style = Stroke(width = 1.dp.toPx()))
        }
    }
}
