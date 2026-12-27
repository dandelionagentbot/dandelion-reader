package app.dandelion.reader.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.HighlightColorPreset
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t

/**
 * Containerless, editorial Highlighter color picker with 6 curated presets and an
 * inline expandable HSV color wheel/spectrum. Shared across Android & Desktop.
 */
@Composable
fun HighlighterColorPicker(
    selectedArgb: Int,
    onColorSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    paletteHeight: Dp = 104.dp,
    compact: Boolean = false,
    initialExpanded: Boolean = false,
) {
    AnnotationColorPickerCore(
        selectedArgb = selectedArgb,
        presets = PdfHighlightColors.PRESETS,
        isDrawingPreview = false,
        title = title,
        onColorSelected = onColorSelected,
        modifier = modifier,
        paletteHeight = paletteHeight,
        compact = compact,
        initialExpanded = initialExpanded,
    )
}

/**
 * Containerless, editorial Drawing Pen color picker matching [HighlighterColorPicker],
 * with a live ink stroke preview, 6 ink presets, and an inline expandable HSV spectrum.
 */
@Composable
fun DrawingColorPicker(
    selectedArgb: Int,
    onColorSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    paletteHeight: Dp = 104.dp,
    compact: Boolean = false,
    initialExpanded: Boolean = false,
) {
    val presets = remember {
        DrawingColors.PRESETS.map { HighlightColorPreset(it.nameEn, it.nameEs, it.argb) }
    }
    AnnotationColorPickerCore(
        selectedArgb = selectedArgb,
        presets = presets,
        isDrawingPreview = true,
        title = title,
        onColorSelected = onColorSelected,
        modifier = modifier,
        paletteHeight = paletteHeight,
        compact = compact,
        initialExpanded = initialExpanded,
    )
}

@Composable
private fun AnnotationColorPickerCore(
    selectedArgb: Int,
    presets: List<HighlightColorPreset>,
    isDrawingPreview: Boolean,
    title: String?,
    onColorSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    paletteHeight: Dp = 104.dp,
    compact: Boolean = false,
    initialExpanded: Boolean = false,
) {
    val cleanArgb = PdfHighlightColors.sanitizeColor(selectedArgb)
    val initialHsv = remember(cleanArgb) { PdfHighlightColors.argbToHsv(cleanArgb) }
    var hue by remember { mutableStateOf(initialHsv.first) }
    var saturation by remember { mutableStateOf(initialHsv.second) }
    var value by remember { mutableStateOf(initialHsv.third) }
    var spectrumExpanded by remember { mutableStateOf(initialExpanded) }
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

    val isPreset = remember(cleanArgb, presets) { presets.any { it.argb == cleanArgb } }
    val activeColor = Color(cleanArgb)
    val darkSurface = Ink.Background.luminance() < 0.45f
    val hexText = remember(cleanArgb) { PdfHighlightColors.toHexRgb(cleanArgb) }
    val lang = LocalAppLanguage.current

    val rainbow = remember {
        listOf(
            Color(0xFFFF3B30),
            Color(0xFFFFCC00),
            Color(0xFF34C759),
            Color(0xFF00C7BE),
            Color(0xFF007AFF),
            Color(0xFFAF52DE),
            Color(0xFFFF2D55),
            Color(0xFFFF3B30),
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 9.dp else 11.dp),
    ) {
        // Unified borderless header row: title + subtle inline live sample + monospace hex
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = Ink.Text,
                )
            } else {
                Spacer(Modifier.width(1.dp))
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isDrawingPreview) {
                    val strokePreviewColor = Color(DrawingColors.displayColorForTheme(cleanArgb, darkSurface))
                    Canvas(
                        modifier = Modifier
                            .width(if (compact) 46.dp else 54.dp)
                            .height(14.dp),
                    ) {
                        val p = Path().apply {
                            moveTo(2f, size.height * 0.72f)
                            cubicTo(
                                size.width * 0.28f, size.height * 0.08f,
                                size.width * 0.52f, size.height * 0.96f,
                                size.width * 0.76f, size.height * 0.34f,
                            )
                            quadraticTo(
                                size.width * 0.89f, size.height * 0.08f,
                                size.width - 2f, size.height * 0.55f,
                            )
                        }
                        drawPath(
                            path = p,
                            color = strokePreviewColor,
                            style = Stroke(
                                width = 2.2.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                } else {
                    // Seamless editorial "Aa" highlight sample directly on the surface (no white pill box)
                    val washColor = if (darkSurface) {
                        Color(PdfHighlightColors.translucentArgb(cleanArgb, 0.28f))
                    } else {
                        Color(PdfHighlightColors.multiplyTintArgb(cleanArgb, 0.45f))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .background(washColor)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "Aa",
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (darkSurface) Ink.Text else Color(0xFF141618),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(1.5.dp)
                                .background(activeColor.copy(alpha = 0.85f), CircleShape),
                        )
                    }
                }

                Text(
                    text = hexText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = Ink.Muted,
                )
            }
        }

        // Single refined row: 6 curated swatches + 7th conic custom-spectrum toggle swatch
        val outerSize = if (compact) 26.dp else 32.dp
        val innerGap = if (compact) 3.dp else 3.5.dp
        val customDesc = t("Custom color palette", "Paleta de color personalizada")

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            presets.forEach { preset ->
                val isSelected = preset.argb == cleanArgb
                val presetName = if (lang == AppLanguage.SPANISH_ES) preset.nameEs else preset.nameEn
                val swatchColor = Color(preset.argb)
                val darkInkOutline = swatchColor.luminance() < 0.08f && darkSurface

                Box(
                    modifier = Modifier
                        .size(outerSize)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.border(1.5.dp, Ink.Text, CircleShape)
                            } else Modifier,
                        )
                        .pointerHoverIcon(PointerIcon.Hand)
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
                    Box(
                        modifier = Modifier
                            .size(if (isSelected) outerSize - innerGap * 2 else outerSize - 3.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (darkInkOutline) 0.9.dp else 0.5.dp,
                                color = if (darkInkOutline) {
                                    Ink.Text.copy(alpha = 0.45f)
                                } else {
                                    Color.Black.copy(alpha = 0.18f)
                                },
                                shape = CircleShape,
                            ),
                    )
                }
            }

            // 7th swatch: custom spectrum color wheel toggle
            val customActive = !isPreset || spectrumExpanded
            val wheelCenterNeutral = Ink.Surface
            Box(
                modifier = Modifier
                    .size(outerSize)
                    .clip(CircleShape)
                    .then(
                        if (customActive) {
                            Modifier.border(1.5.dp, if (!isPreset) Ink.Text else Ink.Accent, CircleShape)
                        } else Modifier,
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { spectrumExpanded = !spectrumExpanded }
                    .semantics {
                        contentDescription = customDesc
                        selected = !isPreset
                    },
                contentAlignment = Alignment.Center,
            ) {
                val ringSize = if (customActive) outerSize - innerGap * 2 else outerSize - 3.dp
                Canvas(modifier = Modifier.size(ringSize)) {
                    val strokeW = 3.2.dp.toPx()
                    drawCircle(
                        brush = Brush.sweepGradient(rainbow),
                        radius = (size.minDimension - strokeW) / 2f,
                        style = Stroke(width = strokeW),
                    )
                    val innerR = (size.minDimension / 2f) - strokeW - 1.dp.toPx()
                    if (innerR > 1f) {
                        drawCircle(
                            color = if (!isPreset) activeColor else wheelCenterNeutral,
                            radius = innerR,
                        )
                    }
                }
            }
        }

        // Sleek inline custom HSV spectrum (expands cleanly on demand — zero outer box container)
        AnimatedVisibility(
            visible = spectrumExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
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
                        .clip(RoundedCornerShape(8.dp))
                        .border(0.5.dp, Ink.Line.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .pointerHoverIcon(PointerIcon.Crosshair)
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
                    val radius = 6.5.dp.toPx()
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
                    drawCircle(color = Color.White, radius = radius, center = Offset(cx, cy), style = Stroke(width = 1.8.dp.toPx()))
                    drawCircle(color = Color.Black.copy(alpha = 0.45f), radius = radius + 0.9.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 0.9.dp.toPx()))
                }

                var hueSize by remember { mutableStateOf(IntSize.Zero) }
                val hueDesc = t("Hue spectrum slider", "Selector de tono")

                fun updateHue(xPx: Float) {
                    val w = hueSize.width.toFloat().coerceAtLeast(1f)
                    val nextH = ((xPx / w).coerceIn(0f, 1f) * 360f).coerceIn(0f, 359.9f)
                    hue = nextH
                    val effectiveS = if (saturation < 0.08f) 0.75f.also { saturation = it } else saturation
                    val effectiveV = if (value < 0.15f) 0.95f.also { value = it } else value
                    latestOnSelected(PdfHighlightColors.hsvToArgb(nextH, effectiveS, effectiveV))
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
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
                    val barHeight = 8.dp.toPx()
                    val barTop = (size.height - barHeight) / 2f
                    val corner = barHeight / 2f
                    drawRoundRect(
                        brush = Brush.horizontalGradient(rainbow),
                        topLeft = Offset(0f, barTop),
                        size = Size(size.width, barHeight),
                        cornerRadius = CornerRadius(corner, corner),
                    )
                    val thumbR = 7.dp.toPx()
                    val thumbX = ((hue / 360f).coerceIn(0f, 1f) * (size.width - thumbR * 2f) + thumbR).coerceIn(thumbR, size.width - thumbR)
                    val thumbY = size.height / 2f
                    drawCircle(color = pureHueColor, radius = thumbR, center = Offset(thumbX, thumbY))
                    drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, thumbY), style = Stroke(width = 1.8.dp.toPx()))
                    drawCircle(color = Color.Black.copy(alpha = 0.4f), radius = thumbR + 0.8.dp.toPx(), center = Offset(thumbX, thumbY), style = Stroke(width = 0.9.dp.toPx()))
                }
            }
        }
    }
}
