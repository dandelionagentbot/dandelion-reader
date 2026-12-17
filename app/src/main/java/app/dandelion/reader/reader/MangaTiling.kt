package app.dandelion.reader.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class ImageStripSlice(
    val pageIndex: Int,
    val sliceIndex: Int,
    val sliceCount: Int,
    val topPx: Int,
    val bottomPx: Int,
    val widthPx: Int,
    val fullHeightPx: Int,
) {
    val sliceHeightPx: Int get() = (bottomPx - topPx).coerceAtLeast(1)
    val aspectRatio: Float get() = widthPx.toFloat() / sliceHeightPx.toFloat()
    val key: String get() = "$pageIndex:$sliceIndex/$sliceCount"
}

data class DoublePageSpread(
    val pageIndices: List<Int>,
) {
    val primaryPage: Int get() = pageIndices.first()
}

object MangaImageTiling {
    /**
     * Maximum tile height for Webtoon slices. Keeping each tile <= 2048px guarantees we stay
     * well below Android's 4096px GPU max texture limit while preserving sharp text and art.
     */
    const val DEFAULT_MAX_TILE_HEIGHT_PX = 2048

    fun computeStripSlices(
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        maxTileHeightPx: Int = DEFAULT_MAX_TILE_HEIGHT_PX,
    ): List<ImageStripSlice> {
        val safeWidth = widthPx.coerceAtLeast(1)
        val safeHeight = heightPx.coerceAtLeast(1)
        val safeMax = maxTileHeightPx.coerceAtLeast(256)
        if (safeHeight <= safeMax) {
            return listOf(
                ImageStripSlice(
                    pageIndex = pageIndex,
                    sliceIndex = 0,
                    sliceCount = 1,
                    topPx = 0,
                    bottomPx = safeHeight,
                    widthPx = safeWidth,
                    fullHeightPx = safeHeight,
                ),
            )
        }
        val count = ceil(safeHeight.toDouble() / safeMax.toDouble()).toInt().coerceAtLeast(2)
        val baseHeight = safeHeight / count
        val out = ArrayList<ImageStripSlice>(count)
        var top = 0
        for (i in 0 until count) {
            val bottom = if (i == count - 1) safeHeight else (top + baseHeight).coerceAtMost(safeHeight)
            out += ImageStripSlice(
                pageIndex = pageIndex,
                sliceIndex = i,
                sliceCount = count,
                topPx = top,
                bottomPx = bottom,
                widthPx = safeWidth,
                fullHeightPx = safeHeight,
            )
            top = bottom
        }
        return out
    }

    /**
     * Pairs portrait pages into 2-page spreads while keeping wide landscape splash pages
     * (aspect ratio > [wideAspectThreshold]) full-width as single-page spreads.
     */
    fun pairDoublePages(
        pageDimensions: List<Pair<Int, Int>>,
        wideAspectThreshold: Float = 1.15f,
    ): List<DoublePageSpread> {
        if (pageDimensions.isEmpty()) return emptyList()
        val spreads = ArrayList<DoublePageSpread>()
        var i = 0
        while (i < pageDimensions.size) {
            val (w, h) = pageDimensions[i]
            val isWide = w > 0 && h > 0 && (w.toFloat() / h.toFloat()) > wideAspectThreshold
            if (isWide || i == pageDimensions.lastIndex) {
                spreads += DoublePageSpread(listOf(i))
                i += 1
            } else {
                val (nw, nh) = pageDimensions[i + 1]
                val nextIsWide = nw > 0 && nh > 0 && (nw.toFloat() / nh.toFloat()) > wideAspectThreshold
                if (nextIsWide) {
                    spreads += DoublePageSpread(listOf(i))
                    i += 1
                } else {
                    spreads += DoublePageSpread(listOf(i, i + 1))
                    i += 2
                }
            }
        }
        return spreads
    }

    fun measureImage(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() <= 0L) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }

    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        reqWidth: Int,
        reqHeight: Int,
    ): Int {
        var sample = 1
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
        while (srcWidth / (sample * 2) >= reqWidth && srcHeight / (sample * 2) >= reqHeight) {
            sample *= 2
        }
        // Always ensure decoded bitmap stays under safe GPU texture limits (3840px).
        while (max(srcWidth / sample, srcHeight / sample) > 3840) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun decodeSliceBitmap(
        file: File,
        slice: ImageStripSlice,
        targetWidthPx: Int,
        cropBorders: Boolean = false,
    ): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null
        val reqW = targetWidthPx.coerceIn(360, 2400)
        val reqH = (slice.sliceHeightPx * (reqW.toFloat() / slice.widthPx.coerceAtLeast(1))).toInt().coerceIn(256, 3072)
        val sample = computeInSampleSize(slice.widthPx, slice.sliceHeightPx, reqW, reqH)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val rawBitmap = if (slice.sliceCount > 1) {
            decodeRegionSafe(file, Rect(0, slice.topPx, slice.widthPx, slice.bottomPx), options)
                ?: decodeFullFallback(file, reqW, 3072)
        } else {
            BitmapFactory.decodeFile(file.path, options)
        } ?: return null

        return if (cropBorders) {
            val cropped = trimSolidBorders(rawBitmap)
            if (cropped !== rawBitmap) rawBitmap.recycle()
            cropped
        } else {
            rawBitmap
        }
    }

    fun decodePageBitmap(
        file: File,
        maxSidePx: Int = 2400,
        cropBorders: Boolean = false,
    ): Bitmap? {
        val dims = measureImage(file) ?: return null
        val sample = computeInSampleSize(dims.first, dims.second, maxSidePx, maxSidePx)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.path, opts) ?: return null
        return if (cropBorders) {
            val cropped = trimSolidBorders(raw)
            if (cropped !== raw) raw.recycle()
            cropped
        } else {
            raw
        }
    }

    private fun decodeRegionSafe(file: File, rect: Rect, options: BitmapFactory.Options): Bitmap? = runCatching {
        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(file.path)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.path, false)
        }
        try {
            decoder.decodeRegion(rect, options)
        } finally {
            decoder.recycle()
        }
    }.getOrNull()

    private fun decodeFullFallback(file: File, maxW: Int, maxH: Int): Bitmap? {
        val dims = measureImage(file) ?: return null
        val sample = computeInSampleSize(dims.first, dims.second, maxW, maxH)
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * Lightweight horizontal/vertical border trim for monochrome white or black page borders
     * (never crops more than 12% per edge so artwork/speech bubbles are never clipped).
     */
    internal fun trimSolidBorders(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 64 || h < 64) return bitmap
        val maxCropX = (w * 0.12f).toInt()
        val maxCropY = (h * 0.08f).toInt()
        val sampleStepY = max(1, h / 32)
        val sampleStepX = max(1, w / 32)

        fun isBorderPixel(color: Int): Boolean {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            val isWhite = r >= 242 && g >= 242 && b >= 242
            val isBlack = r <= 14 && g <= 14 && b <= 14
            return isWhite || isBlack
        }

        var left = 0
        while (left < maxCropX) {
            var uniform = true
            var y = 0
            while (y < h) {
                if (!isBorderPixel(bitmap.getPixel(left, y))) { uniform = false; break }
                y += sampleStepY
            }
            if (!uniform) break
            left += 2
        }

        var right = w - 1
        while (right > w - 1 - maxCropX) {
            var uniform = true
            var y = 0
            while (y < h) {
                if (!isBorderPixel(bitmap.getPixel(right, y))) { uniform = false; break }
                y += sampleStepY
            }
            if (!uniform) break
            right -= 2
        }

        var top = 0
        while (top < maxCropY) {
            var uniform = true
            var x = left
            while (x <= right) {
                if (!isBorderPixel(bitmap.getPixel(x, top))) { uniform = false; break }
                x += sampleStepX
            }
            if (!uniform) break
            top += 2
        }

        var bottom = h - 1
        while (bottom > h - 1 - maxCropY) {
            var uniform = true
            var x = left
            while (x <= right) {
                if (!isBorderPixel(bitmap.getPixel(x, bottom))) { uniform = false; break }
                x += sampleStepX
            }
            if (!uniform) break
            bottom -= 2
        }

        val newW = (right - left + 1).coerceAtLeast(32)
        val newH = (bottom - top + 1).coerceAtLeast(32)
        if (left < 4 && top < 4 && newW > w - 8 && newH > h - 8) return bitmap
        return runCatching { Bitmap.createBitmap(bitmap, left, top, min(newW, w - left), min(newH, h - top)) }
            .getOrDefault(bitmap)
    }
}

class MangaBitmapCache(maxBytes: Int = ((Runtime.getRuntime().maxMemory() / 8L).coerceIn(16L * 1024 * 1024, 64L * 1024 * 1024)).toInt()) {
    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }
    fun put(key: String, bitmap: Bitmap) { cache.put(key, bitmap) }
    fun clear() { cache.evictAll() }
}
