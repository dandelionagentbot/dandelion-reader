package app.dandelion.reader.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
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
    val part: Int = -1,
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

    private val dimsCache = object : LruCache<String, Pair<Int, Int>>(512) {}

    private class PooledRegionDecoder(val decoder: BitmapRegionDecoder) {
        val decodeLock = Any()
        var inUse = 0
        var evicted = false
    }

    private val decoderPoolLock = Any()
    private val decoderPool = object : LruCache<String, PooledRegionDecoder>(4) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: PooledRegionDecoder, newValue: PooledRegionDecoder?) {
            var shouldRecycle = false
            synchronized(decoderPoolLock) {
                oldValue.evicted = true
                if (oldValue.inUse == 0) shouldRecycle = true
            }
            if (shouldRecycle) runCatching { oldValue.decoder.recycle() }
        }
    }

    fun clearDecoderPool() {
        synchronized(decoderPoolLock) {
            decoderPool.evictAll()
        }
    }

    private fun fileCacheKey(file: File): String = "${file.path}:${file.length()}:${file.lastModified()}"

    fun measureImage(file: File): Pair<Int, Int>? {
        if (!file.isFile) return null
        val len = file.length()
        if (len <= 0L) return null
        val key = "${file.path}:$len:${file.lastModified()}"
        dimsCache.get(key)?.let { return it }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) {
            (opts.outWidth to opts.outHeight).also { dimsCache.put(key, it) }
        } else null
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
                ?: decodeSliceFromFullFallback(file, slice, reqW)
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
        knownWidthPx: Int = 0,
        knownHeightPx: Int = 0,
    ): Bitmap? {
        val dims = if (knownWidthPx > 0 && knownHeightPx > 0) {
            knownWidthPx to knownHeightPx
        } else {
            measureImage(file) ?: return null
        }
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

    private fun acquireDecoder(file: File): PooledRegionDecoder? {
        val key = fileCacheKey(file)
        synchronized(decoderPoolLock) {
            decoderPool.get(key)?.let { existing ->
                if (!existing.evicted) {
                    existing.inUse++
                    return existing
                }
            }
        }
        val freshDecoder = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(file.path)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(file.path, false)
            }
        }.getOrNull() ?: return null

        val fresh = PooledRegionDecoder(freshDecoder)
        var duplicateToRecycle: BitmapRegionDecoder? = null
        val chosen = synchronized(decoderPoolLock) {
            val raced = decoderPool.get(key)
            if (raced != null && !raced.evicted) {
                duplicateToRecycle = freshDecoder
                raced.inUse++
                raced
            } else {
                fresh.inUse = 1
                decoderPool.put(key, fresh)
                fresh
            }
        }
        duplicateToRecycle?.let { runCatching { it.recycle() } }
        return chosen
    }

    private fun releaseDecoder(entry: PooledRegionDecoder) {
        var shouldRecycle = false
        synchronized(decoderPoolLock) {
            entry.inUse--
            if (entry.evicted && entry.inUse <= 0) shouldRecycle = true
        }
        if (shouldRecycle) runCatching { entry.decoder.recycle() }
    }

    private fun decodeRegionSafe(file: File, rect: Rect, options: BitmapFactory.Options): Bitmap? {
        val pooled = acquireDecoder(file) ?: return null
        return try {
            synchronized(pooled.decodeLock) {
                runCatching { pooled.decoder.decodeRegion(rect, options) }.getOrNull()
            }
        } finally {
            releaseDecoder(pooled)
        }
    }

    private fun decodeSliceFromFullFallback(file: File, slice: ImageStripSlice, maxW: Int): Bitmap? {
        val full = decodeFullFallback(file, maxW, 3840) ?: return null
        val fullH = full.height
        val fullW = full.width
        if (fullH <= 1 || fullW <= 1 || slice.fullHeightPx <= 0) return full
        val scaledTop = ((slice.topPx.toFloat() / slice.fullHeightPx) * fullH).toInt().coerceIn(0, fullH - 1)
        val scaledBottom = ((slice.bottomPx.toFloat() / slice.fullHeightPx) * fullH).toInt().coerceIn(scaledTop + 1, fullH)
        val cropH = (scaledBottom - scaledTop).coerceAtLeast(1)
        return try {
            Bitmap.createBitmap(full, 0, scaledTop, fullW, cropH)
        } catch (_: Throwable) {
            null
        } finally {
            full.recycle()
        }
    }

    private fun decodeFullFallback(file: File, maxW: Int, maxH: Int): Bitmap? {
        val dims = measureImage(file) ?: return null
        val sample = computeInSampleSize(dims.first, dims.second, maxW, maxH)
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * Fast horizontal/vertical border trim for monochrome white or black page borders
     * using batched getPixels() strips instead of per-pixel JNI calls
     * (never crops more than 12% per edge so artwork/speech bubbles are never clipped).
     */
    internal fun trimSolidBorders(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 64 || h < 64) return bitmap
        val maxCropX = (w * 0.12f).toInt().coerceAtLeast(1)
        val maxCropY = (h * 0.08f).toInt().coerceAtLeast(1)
        val sampleStepY = max(1, h / 32)
        val sampleStepX = max(1, w / 32)

        fun isBorderPixel(color: Int): Boolean {
            val r = (color ushr 16) and 0xFF
            val g = (color ushr 8) and 0xFF
            val b = color and 0xFF
            val isWhite = r >= 242 && g >= 242 && b >= 242
            val isBlack = r <= 14 && g <= 14 && b <= 14
            return isWhite || isBlack
        }

        // Read left & right edge bands in two single JNI calls instead of thousands of getPixel() calls.
        val sideBuf = IntArray(maxCropX * h)
        bitmap.getPixels(sideBuf, 0, maxCropX, 0, 0, maxCropX, h)
        var left = 0
        while (left < maxCropX) {
            var uniform = true
            var y = 0
            while (y < h) {
                if (!isBorderPixel(sideBuf[y * maxCropX + left])) { uniform = false; break }
                y += sampleStepY
            }
            if (!uniform) break
            left += 2
        }

        val rightBandStart = w - maxCropX
        bitmap.getPixels(sideBuf, 0, maxCropX, rightBandStart, 0, maxCropX, h)
        var right = w - 1
        while (right > w - 1 - maxCropX) {
            val localX = right - rightBandStart
            var uniform = true
            var y = 0
            while (y < h) {
                if (!isBorderPixel(sideBuf[y * maxCropX + localX])) { uniform = false; break }
                y += sampleStepY
            }
            if (!uniform) break
            right -= 2
        }

        val spanW = (right - left + 1).coerceAtLeast(1)
        val topBottomBuf = IntArray(spanW * maxCropY)
        bitmap.getPixels(topBottomBuf, 0, spanW, left, 0, spanW, maxCropY)
        var top = 0
        while (top < maxCropY) {
            val rowOffset = top * spanW
            var uniform = true
            var dx = 0
            while (dx < spanW) {
                if (!isBorderPixel(topBottomBuf[rowOffset + dx])) { uniform = false; break }
                dx += sampleStepX
            }
            if (!uniform) break
            top += 2
        }

        val bottomBandStart = h - maxCropY
        bitmap.getPixels(topBottomBuf, 0, spanW, left, bottomBandStart, spanW, maxCropY)
        var bottom = h - 1
        while (bottom > h - 1 - maxCropY) {
            val rowOffset = (bottom - bottomBandStart) * spanW
            var uniform = true
            var dx = 0
            while (dx < spanW) {
                if (!isBorderPixel(topBottomBuf[rowOffset + dx])) { uniform = false; break }
                dx += sampleStepX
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

class MangaBitmapCache(
    private val maxBytes: Int = ((Runtime.getRuntime().maxMemory() / 4L).coerceIn(32L * 1024 * 1024, 112L * 1024 * 1024)).toInt(),
) {
    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }
    fun put(key: String, bitmap: Bitmap) { cache.put(key, bitmap) }
    fun clear() { cache.evictAll() }
    fun trimToFraction(keepFraction: Float) {
        val clamped = keepFraction.coerceIn(0f, 1f)
        if (clamped <= 0f) cache.evictAll()
        else cache.trimToSize((maxBytes * clamped).toInt().coerceAtLeast(0))
    }

    /**
     * Returns a cached bitmap or coalesces concurrent decode requests for the same [key] so
     * proactive pre-decoding and visible composables never decode the same image twice.
     */
    suspend fun getOrDecode(
        key: String,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        decode: () -> Bitmap?,
    ): Bitmap? {
        repeat(2) {
            get(key)?.let { return it }
            val ours = CompletableDeferred<Bitmap?>()
            val existing = inFlight.putIfAbsent(key, ours)
            if (existing != null) {
                existing.await()?.takeIf { !it.isRecycled }?.let { return it }
                get(key)?.let { return it }
                // Existing decode was cancelled or failed; retry once.
            } else {
                return try {
                    val decoded = withContext(dispatcher) { decode() }
                    if (decoded != null && !decoded.isRecycled) {
                        cache.put(key, decoded)
                    }
                    ours.complete(decoded)
                    decoded
                } catch (e: Throwable) {
                    ours.complete(null)
                    throw e
                } finally {
                    inFlight.remove(key, ours)
                }
            }
        }
        return get(key)
    }

    companion object {
        fun pageKey(chapterId: String, pageIndex: Int, cropBorders: Boolean): String =
            "$chapterId:page:$pageIndex:$cropBorders"

        fun sliceKey(chapterId: String, sliceKey: String, targetWidthPx: Int, cropBorders: Boolean): String =
            "$chapterId:$sliceKey:$targetWidthPx:$cropBorders"
    }
}
