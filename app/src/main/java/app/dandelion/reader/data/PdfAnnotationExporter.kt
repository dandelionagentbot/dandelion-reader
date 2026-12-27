package app.dandelion.reader.data

import android.content.Context
import app.dandelion.reader.reader.PdfDocumentTools
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * Embeds Dandelion Reader's locally saved highlights, comments, and freehand drawings
 * into an exported/shared PDF as standard PDF Highlight + Popup + Ink annotations with
 * vector appearance streams (`/AP /N`) so every PDF viewer renders and preserves them cleanly.
 */
object PdfAnnotationExporter {
    private const val PDFBOX_RAM_BUDGET_BYTES = 12L * 1024L * 1024L

    fun exportAnnotated(
        context: Context?,
        sourcePdf: File,
        outputFile: File,
        highlights: List<PdfHighlightEntity>,
        drawings: List<PdfDrawingEntity>,
        password: String? = null,
    ) {
        if (!sourcePdf.isFile || sourcePdf.length() <= 0L) {
            throw IOException("Source PDF file could not be found.")
        }
        outputFile.parentFile?.mkdirs()
        if (highlights.isEmpty() && drawings.isEmpty()) {
            sourcePdf.inputStream().use { inp ->
                outputFile.outputStream().use { out -> inp.copyTo(out) }
            }
            return
        }

        PdfDocumentTools.ensureInitialized(context)
        val mem = MemoryUsageSetting.setupMixed(PDFBOX_RAM_BUDGET_BYTES)
        val doc = if (password != null) PDDocument.load(sourcePdf, password, mem) else PDDocument.load(sourcePdf, mem)
        doc.use { pdDoc ->
            val highlightsByPage = highlights.groupBy { it.page }
            val drawingsByPage = drawings.groupBy { it.page }
            val annotatedPages = (highlightsByPage.keys + drawingsByPage.keys).sorted()

            for (pageIndex in annotatedPages) {
                if (pageIndex !in 0 until pdDoc.numberOfPages) continue
                val pdPage = pdDoc.getPage(pageIndex)
                val cropBox = pdPage.cropBox ?: pdPage.mediaBox
                val rotation = ((pdPage.rotation % 360) + 360) % 360

                highlightsByPage[pageIndex]?.forEach { hl ->
                    addHighlightAnnotation(pdDoc, pdPage, cropBox, rotation, hl)
                }
                drawingsByPage[pageIndex]?.forEach { dr ->
                    addDrawingAnnotation(pdDoc, pdPage, cropBox, rotation, dr)
                }
            }

            val tmp = File(outputFile.parentFile, "${outputFile.name}.part")
            try {
                pdDoc.save(tmp)
                if (outputFile.exists() && !outputFile.delete()) {
                    tmp.inputStream().use { inp -> outputFile.outputStream().use { out -> inp.copyTo(out) } }
                    tmp.delete()
                } else if (!tmp.renameTo(outputFile)) {
                    tmp.inputStream().use { inp -> outputFile.outputStream().use { out -> inp.copyTo(out) } }
                    tmp.delete()
                }
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
        }
    }

    internal fun normalizedToPdfPoint(
        nx: Float,
        ny: Float,
        cropBox: PDRectangle,
        rotation: Int,
    ): Pair<Float, Float> {
        val cx = nx.coerceIn(0f, 1f)
        val cy = ny.coerceIn(0f, 1f)
        val cw = cropBox.width
        val ch = cropBox.height
        val llx = cropBox.lowerLeftX
        val lly = cropBox.lowerLeftY
        return when (((rotation % 360) + 360) % 360) {
            90 -> (llx + cy * cw) to (lly + cx * ch)
            180 -> (llx + (1f - cx) * cw) to (lly + cy * ch)
            270 -> (llx + (1f - cy) * cw) to (lly + (1f - cx) * ch)
            else -> (llx + cx * cw) to (lly + (1f - cy) * ch)
        }
    }

    private fun normalizedRectToPdfRect(
        rect: HighlightRect,
        cropBox: PDRectangle,
        rotation: Int,
    ): PDRectangle {
        val (x0, y0) = normalizedToPdfPoint(rect.left, rect.top, cropBox, rotation)
        val (x1, y1) = normalizedToPdfPoint(rect.right, rect.bottom, cropBox, rotation)
        val minX = min(x0, x1)
        val minY = min(y0, y1)
        val maxX = max(x0, x1)
        val maxY = max(y0, y1)
        return PDRectangle(minX, minY, (maxX - minX).coerceAtLeast(0.5f), (maxY - minY).coerceAtLeast(0.5f))
    }

    private fun addHighlightAnnotation(
        doc: PDDocument,
        page: PDPage,
        cropBox: PDRectangle,
        rotation: Int,
        hl: PdfHighlightEntity,
    ) {
        val normRects = PdfHighlightCodec.decodeRects(hl.rectsJson)
        if (normRects.isEmpty()) return
        val pdfRects = normRects.map { normalizedRectToPdfRect(it, cropBox, rotation) }

        var unionMinX = Float.POSITIVE_INFINITY
        var unionMinY = Float.POSITIVE_INFINITY
        var unionMaxX = Float.NEGATIVE_INFINITY
        var unionMaxY = Float.NEGATIVE_INFINITY
        val quads = FloatArray(pdfRects.size * 8)

        pdfRects.forEachIndexed { idx, r ->
            unionMinX = min(unionMinX, r.lowerLeftX)
            unionMinY = min(unionMinY, r.lowerLeftY)
            unionMaxX = max(unionMaxX, r.upperRightX)
            unionMaxY = max(unionMaxY, r.upperRightY)
            val base = idx * 8
            // PDF QuadPoints order: top-left, top-right, bottom-left, bottom-right
            quads[base] = r.lowerLeftX
            quads[base + 1] = r.upperRightY
            quads[base + 2] = r.upperRightX
            quads[base + 3] = r.upperRightY
            quads[base + 4] = r.lowerLeftX
            quads[base + 5] = r.lowerLeftY
            quads[base + 6] = r.upperRightX
            quads[base + 7] = r.lowerLeftY
        }

        val pad = 1.5f
        val unionRect = PDRectangle(
            unionMinX - pad,
            unionMinY - pad,
            (unionMaxX - unionMinX + pad * 2f).coerceAtLeast(1f),
            (unionMaxY - unionMinY + pad * 2f).coerceAtLeast(1f),
        )
        val clean = PdfHighlightColors.sanitizeColor(hl.colorArgb)
        val rf = ((clean ushr 16) and 0xFF) / 255f
        val gf = ((clean ushr 8) and 0xFF) / 255f
        val bf = (clean and 0xFF) / 255f

        val annot = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).apply {
            rectangle = unionRect
            quadPoints = quads
            color = PDColor(floatArrayOf(rf, gf, bf), PDDeviceRGB.INSTANCE)
            constantOpacity = 0.42f
            titlePopup = "Dandelion Reader"
            setPrinted(true)
            if (hl.comment.isNotBlank()) {
                contents = hl.comment
            }
        }

        // Build vector appearance stream so PDFRenderer, PDFium, Chrome, Preview, and printers show it accurately.
        val apStream = PDAppearanceStream(doc).apply {
            bBox = PDRectangle(0f, 0f, unionRect.width, unionRect.height)
            resources = PDResources()
        }
        val gs = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = 0.42f
            strokingAlphaConstant = 0.85f
            blendMode = BlendMode.MULTIPLY
        }
        PDAppearanceContentStream(apStream).use { cs ->
            cs.setGraphicsStateParameters(gs)
            cs.setNonStrokingColor(rf, gf, bf)
            for (r in pdfRects) {
                cs.addRect(r.lowerLeftX - unionRect.lowerLeftX, r.lowerLeftY - unionRect.lowerLeftY, r.width, r.height)
                cs.fill()
            }
            if (hl.comment.isNotBlank()) {
                cs.setStrokingColor(rf, gf, bf)
                cs.setLineWidth(1.2f)
                for (r in pdfRects) {
                    val x0 = r.lowerLeftX - unionRect.lowerLeftX
                    val y0 = r.lowerLeftY - unionRect.lowerLeftY
                    cs.moveTo(x0, y0)
                    cs.lineTo(x0 + r.width, y0)
                    cs.stroke()
                }
            }
        }
        annot.appearance = PDAppearanceDictionary().apply { setNormalAppearance(apStream) }
        page.annotations.add(annot)

        if (hl.comment.isNotBlank()) {
            val popup = PDAnnotationPopup().apply {
                rectangle = PDRectangle(unionRect.upperRightX, unionRect.lowerLeftY, 180f, 96f)
                parent = annot
                open = false
            }
            annot.popup = popup
            page.annotations.add(popup)
        }
    }

    private fun addDrawingAnnotation(
        doc: PDDocument,
        page: PDPage,
        cropBox: PDRectangle,
        rotation: Int,
        drawing: PdfDrawingEntity,
    ) {
        val normPoints = DrawingCodec.decodePoints(drawing.pointsJson)
        if (normPoints.isEmpty()) return

        val rotated = rotation == 90 || rotation == 270
        val visualWidthPt = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
        val strokeWidthPt = (DrawingColors.sanitizeStrokeWidth(drawing.strokeWidth) * visualWidthPt).coerceIn(0.8f, 24f)

        val pdfPoints = normPoints.map { normalizedToPdfPoint(it.x, it.y, cropBox, rotation) }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        val strokeCos = COSArray()
        for ((px, py) in pdfPoints) {
            minX = min(minX, px)
            minY = min(minY, py)
            maxX = max(maxX, px)
            maxY = max(maxY, py)
            strokeCos.add(COSFloat(px))
            strokeCos.add(COSFloat(py))
        }
        val pad = strokeWidthPt + 2f
        val rect = PDRectangle(
            minX - pad,
            minY - pad,
            (maxX - minX + pad * 2f).coerceAtLeast(strokeWidthPt * 2f + 2f),
            (maxY - minY + pad * 2f).coerceAtLeast(strokeWidthPt * 2f + 2f),
        )

        val clean = DrawingColors.sanitizeColor(drawing.colorArgb)
        val rf = ((clean ushr 16) and 0xFF) / 255f
        val gf = ((clean ushr 8) and 0xFF) / 255f
        val bf = (clean and 0xFF) / 255f

        val inkList = COSArray().apply { add(strokeCos) }
        val annot = PDAnnotationMarkup().apply {
            cosObject.setName(COSName.SUBTYPE, "Ink")
            cosObject.setItem(COSName.getPDFName("InkList"), inkList)
            rectangle = rect
            color = PDColor(floatArrayOf(rf, gf, bf), PDDeviceRGB.INSTANCE)
            titlePopup = "Dandelion Reader"
            setPrinted(true)
            borderStyle = PDBorderStyleDictionary().apply {
                width = strokeWidthPt
                style = PDBorderStyleDictionary.STYLE_SOLID
            }
        }

        val apStream = PDAppearanceStream(doc).apply {
            bBox = PDRectangle(0f, 0f, rect.width, rect.height)
            resources = PDResources()
        }
        PDAppearanceContentStream(apStream).use { cs ->
            cs.setStrokingColor(rf, gf, bf)
            cs.setNonStrokingColor(rf, gf, bf)
            cs.setLineWidth(strokeWidthPt)
            cs.setLineCapStyle(1) // Round cap
            cs.setLineJoinStyle(1) // Round join
            if (pdfPoints.size == 1) {
                val (px, py) = pdfPoints[0]
                val lx = px - rect.lowerLeftX
                val ly = py - rect.lowerLeftY
                cs.moveTo(lx, ly)
                cs.lineTo(lx + 0.05f, ly)
                cs.stroke()
            } else {
                val first = pdfPoints[0]
                cs.moveTo(first.first - rect.lowerLeftX, first.second - rect.lowerLeftY)
                for (i in 1 until pdfPoints.size) {
                    val pt = pdfPoints[i]
                    cs.lineTo(pt.first - rect.lowerLeftX, pt.second - rect.lowerLeftY)
                }
                cs.stroke()
            }
        }
        annot.appearance = PDAppearanceDictionary().apply { setNormalAppearance(apStream) }
        page.annotations.add(annot)
    }
}
