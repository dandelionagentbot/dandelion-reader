package app.dandelion.reader.data

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared pixel analysis and 2:3 book-cover framing math for local PDF first-page thumbnails.
 *
 * Distinguishes illustrated / full-bleed book covers (kept untouched at full vibrancy) from
 * white-margin academic papers and manuscripts (cleanly framed at exact 2:3 aspect ratio on
 * warm archival ivory so text is never sliced off at the edges and blends harmoniously on the shelf).
 */
data class PdfCoverAnalysis(
    val isBlankPage: Boolean,
    val isWhitePaperDocument: Boolean,
    val inkLeft: Float,
    val inkTop: Float,
    val inkRight: Float,
    val inkBottom: Float,
)

data class FramedCropRect(
    val srcLeft: Int,
    val srcTop: Int,
    val srcWidth: Int,
    val srcHeight: Int,
    val dstLeft: Int,
    val dstTop: Int,
    val dstWidth: Int,
    val dstHeight: Int,
)

object LocalCoverFraming {
    const val COVER_WIDTH = 480
    const val COVER_HEIGHT = 720

    // Warm archival paper tone (#F6F3EC): blends gently on dark themes and stays clean on Light theme.
    const val PAPER_BG_R = 246
    const val PAPER_BG_G = 243
    const val PAPER_BG_B = 236
    const val PAPER_BG_ARGB: Int = (0xFF shl 24) or (PAPER_BG_R shl 16) or (PAPER_BG_G shl 8) or PAPER_BG_B

    private const val NEAR_WHITE_THRESHOLD = 240
    private const val INK_THRESHOLD = 236

    fun analyze(width: Int, height: Int, argbPixels: IntArray): PdfCoverAnalysis {
        if (width < 16 || height < 16 || argbPixels.size < width * height) {
            return PdfCoverAnalysis(
                isBlankPage = true,
                isWhitePaperDocument = true,
                inkLeft = 0f,
                inkTop = 0f,
                inkRight = 1f,
                inkBottom = 1f,
            )
        }
        val step = max(1, min(width, height) / 240)
        val borderX = max(2, (width * 0.035f).roundToInt())
        val borderY = max(2, (height * 0.035f).roundToInt())
        val marginGuardX = max(1, (width * 0.01f).roundToInt())
        val marginGuardY = max(1, (height * 0.01f).roundToInt())

        var totalSampled = 0
        var nearWhiteSampled = 0
        var borderSampled = 0
        var borderWhiteSampled = 0
        var inkSampled = 0

        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1

        var y = 0
        while (y < height) {
            val rowOff = y * width
            val inBorderY = y < borderY || y >= height - borderY
            val insideGuardY = y >= marginGuardY && y < height - marginGuardY
            var x = 0
            while (x < width) {
                val px = argbPixels[rowOff + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val isNearWhite = r >= NEAR_WHITE_THRESHOLD && g >= NEAR_WHITE_THRESHOLD && b >= NEAR_WHITE_THRESHOLD
                val isInk = r < INK_THRESHOLD || g < INK_THRESHOLD || b < INK_THRESHOLD

                totalSampled++
                if (isNearWhite) nearWhiteSampled++
                if (inBorderY || x < borderX || x >= width - borderX) {
                    borderSampled++
                    if (isNearWhite) borderWhiteSampled++
                }
                if (isInk && insideGuardY && x >= marginGuardX && x < width - marginGuardX) {
                    inkSampled++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += step
            }
            y += step
        }

        val inkFraction = inkSampled.toFloat() / totalSampled.coerceAtLeast(1)
        val whiteFraction = nearWhiteSampled.toFloat() / totalSampled.coerceAtLeast(1)
        val borderWhiteFraction = borderWhiteSampled.toFloat() / borderSampled.coerceAtLeast(1)

        if (inkFraction < 0.0012f || maxX < minX || maxY < minY) {
            return PdfCoverAnalysis(
                isBlankPage = true,
                isWhitePaperDocument = true,
                inkLeft = 0f,
                inkTop = 0f,
                inkRight = 1f,
                inkBottom = 1f,
            )
        }

        val isWhitePaper = borderWhiteFraction >= 0.88f && whiteFraction >= 0.70f
        return PdfCoverAnalysis(
            isBlankPage = false,
            isWhitePaperDocument = isWhitePaper,
            inkLeft = (minX.toFloat() / width).coerceIn(0f, 1f),
            inkTop = (minY.toFloat() / height).coerceIn(0f, 1f),
            inkRight = ((maxX + step).toFloat() / width).coerceIn(0f, 1f),
            inkBottom = ((maxY + step).toFloat() / height).coerceIn(0f, 1f),
        )
    }

    /**
     * Computes clean source & destination rectangles to frame a white-paper page onto a 2:3
     * archival cover without clipping horizontal text or distorting aspect ratio.
     */
    fun computePaperFrame(
        srcWidth: Int,
        srcHeight: Int,
        analysis: PdfCoverAnalysis,
        dstCanvasWidth: Int = COVER_WIDTH,
        dstCanvasHeight: Int = COVER_HEIGHT,
    ): FramedCropRect {
        val padX = (dstCanvasWidth * 0.062f).roundToInt()
        val padTop = (dstCanvasHeight * 0.055f).roundToInt()
        val padBottom = (dstCanvasHeight * 0.045f).roundToInt()
        val availW = (dstCanvasWidth - padX * 2).coerceAtLeast(1)
        val availH = (dstCanvasHeight - padTop - padBottom).coerceAtLeast(1)

        // Trim only excess blank outer margins horizontally while preserving symmetric balance & min span.
        val rawSpanX = (analysis.inkRight - analysis.inkLeft).coerceAtLeast(0.05f)
        val effectiveLeftNorm: Float
        val effectiveRightNorm: Float
        if (rawSpanX < 0.62f) {
            val center = (analysis.inkLeft + analysis.inkRight) * 0.5f
            val half = 0.34f
            effectiveLeftNorm = (center - half).coerceIn(0f, 1f - half * 2f)
            effectiveRightNorm = (effectiveLeftNorm + half * 2f).coerceAtMost(1f)
        } else {
            val sideBreath = 0.018f
            effectiveLeftNorm = (analysis.inkLeft - sideBreath).coerceAtLeast(0f)
            effectiveRightNorm = (analysis.inkRight + sideBreath).coerceAtMost(1f)
        }

        val topBreath = 0.015f
        val effectiveTopNorm = (analysis.inkTop - topBreath).coerceIn(0f, 0.35f)
        val cropLeft = (effectiveLeftNorm * srcWidth).roundToInt().coerceIn(0, srcWidth - 1)
        val cropRight = (effectiveRightNorm * srcWidth).roundToInt().coerceIn(cropLeft + 1, srcWidth)
        val cropW = (cropRight - cropLeft).coerceAtLeast(1)

        val cropTop = (effectiveTopNorm * srcHeight).roundToInt().coerceIn(0, srcHeight - 1)
        val remainingSrcH = (srcHeight - cropTop).coerceAtLeast(1)

        // Scale to fit the cropped ink width cleanly into availW; crop bottom cleanly if taller than availH.
        val scaleByWidth = availW.toFloat() / cropW.toFloat()
        val neededSrcH = (availH / scaleByWidth).roundToInt().coerceAtLeast(1)
        val usedSrcH = min(remainingSrcH, neededSrcH)
        val dstH = (usedSrcH * scaleByWidth).roundToInt().coerceIn(1, availH)

        return FramedCropRect(
            srcLeft = cropLeft,
            srcTop = cropTop,
            srcWidth = cropW,
            srcHeight = usedSrcH,
            dstLeft = padX,
            dstTop = padTop,
            dstWidth = availW,
            dstHeight = dstH,
        )
    }

    /** Multiplies a source RGB pixel against warm archival paper tone (#F6F3EC). */
    fun tintPixelToArchivalPaper(argb: Int): Int {
        val r = (((argb ushr 16) and 0xFF) * PAPER_BG_R + 127) / 255
        val g = (((argb ushr 8) and 0xFF) * PAPER_BG_G + 127) / 255
        val b = ((argb and 0xFF) * PAPER_BG_B + 127) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
