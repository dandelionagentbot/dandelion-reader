package app.dandelion.reader.reader

import android.content.Context
import android.graphics.*
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

data class RenderKey(
    val page: Int,
    val level: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
    val exactWidth: Int = 0,
    val part: Int = -1,
)

/**
 * High-throughput PDF rendering engine with:
 * - Single-pass full-page rendering up to 2048×3072px and 1024px zoom tiles
 * - 1/8-octave scale quantization (minimizing pixel oversampling and memory waste)
 * - Parallel off-PDFium lossless disk cache hydration & async complexity-aware disk persistence
 * - GPU texture pre-upload (`prepareToDraw`) on background threads
 * - Piggybacked native link extraction on API 35+ (zero extra `openPage` calls)
 * - Deferred, time-budgeted background page measurement that never steals active render bursts
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfEngine private constructor(
    val file: File,
    val fileLength: Long,
    val fileLastModified: Long,
    private val appContext: Context?,
    private val renderer: PdfRenderer,
    initialPages: List<PageSize>,
    private val measuredMask: BitSet,
    private val dispatcher: ExecutorCoroutineDispatcher,
    private val initialPageIndex: Int,
    initialCropEnabled: Boolean,
    initialCrops: Map<Int, PageCrop>,
    val diskHandle: PdfRenderDiskCache.DocumentHandle?,
    private val tempUnlockedFile: File? = null,
    private val onPagesMeasured: ((List<PageSize>) -> Unit)?,
    private val onCropsChanged: ((Map<Int, PageCrop>) -> Unit)?,
) : AutoCloseable {
    private val pageList = CopyOnWriteArrayList(initialPages)
    val pages: List<PageSize> get() = pageList
    private val cacheBudgets = computeCacheBudgets(Runtime.getRuntime().maxMemory())
    private val budget = cacheBudgets.totalBytes
    private val previewBudget = cacheBudgets.previewBytes
    val fullPageBudget = cacheBudgets.fullPageBytes
    val tileBudget = cacheBudgets.tileBytes

    private fun cache(bytes: Int) = object : LruCache<RenderKey, Bitmap>(bytes) {
        override fun sizeOf(key: RenderKey, value: Bitmap) = value.allocationByteCount
        // Do not recycle an evicted bitmap: Android's render thread may still reference it.
    }

    private val previews = cache(previewBudget)
    private val fullPages = cache(fullPageBudget)
    private val tiles = cache(tileBudget)
    private val latestFullPageKey = ConcurrentHashMap<Int, RenderKey>()
    private val recentTileLevels = ConcurrentHashMap<Int, IntArray>()
    private val linksCache = LruCache<Int, List<PdfLink>>(128)
    private val crops = ConcurrentHashMap<Int, PageCrop>(initialCrops)
    private val requests = Channel<List<RenderKey>>(Channel.CONFLATED)
    private val diskDecodeRequests = Channel<List<RenderKey>>(Channel.CONFLATED)
    private val diskWriteQueue = Channel<Pair<String, Bitmap>>(
        capacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var renderPage: PdfRenderer.Page? = null
    private var renderPageIndex = -1
    private var nextMeasureIndex = 0
    private var pagesPersisted = measuredMask.cardinality() >= initialPages.size
    @Volatile private var cropsDirty = false
    private var lastCropFlushAt = 0L
    private val failed = java.util.Collections.synchronizedSet(HashSet<RenderKey>())
    private val failedPages = java.util.Collections.synchronizedSet(HashSet<Int>())
    private val diskDecodingKeys = ConcurrentHashMap.newKeySet<RenderKey>()
    private val cropGeneration = AtomicLong(0L)
    val firstRenderDone = CompletableDeferred<Unit>()
    @Volatile var cropEnabled: Boolean = initialCropEnabled; private set
    @Volatile var onRendered: (() -> Unit)? = null
    @Volatile var onCropUpdated: (() -> Unit)? = null
    @Volatile var onGeometryUpdated: (() -> Unit)? = null
    @Volatile var onError: (() -> Unit)? = null
    @Volatile private var closed = false
    @Volatile private var lastRequest: List<RenderKey> = emptyList()
    val cacheBytes: Int get() = previews.size() + fullPages.size() + tiles.size()
    val cacheLimit: Int get() = budget
    val isClosed: Boolean get() = closed

    init {
        if (diskHandle != null) {
            startDiskPipelines(diskHandle)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var work: List<RenderKey> = emptyList()
                while (isActive) {
                    work = requests.tryReceive().getOrNull() ?: if (!pagesPersisted) {
                        // Briefly yield before background measurement so interactive swipes and zoom
                        // bursts keep the active native page hot without eviction.
                        val incoming = if (renderPage != null) {
                            withTimeoutOrNull(MEASURE_IDLE_DELAY_MS) { requests.receive() }
                        } else null
                        if (incoming != null) {
                            incoming
                        } else {
                            measureNextChunk()
                            continue
                        }
                    } else {
                        maybeFlushCrops(force = true)
                        // Keep the active native PdfRenderer.Page warm briefly so pinch-zoom and
                        // incremental tile batches reuse PDFium's parsed page & decoded-image cache.
                        if (renderPage != null) {
                            withTimeoutOrNull(PAGE_IDLE_KEEPALIVE_MS) { requests.receive() } ?: run {
                                closeRenderPage()
                                requests.receive()
                            }
                        } else {
                            requests.receive()
                        }
                    }
                    var index = 0
                    while (index < work.size && isActive) {
                        requests.tryReceive().getOrNull()?.let { work = it; index = 0 }
                        if (index >= work.size) break
                        val key = work[index++]
                        if (isSatisfiedInMemory(key) || failed.contains(key)) continue
                        if (shouldDeferToDiskDecoder(key)) continue
                        val genBefore = cropGeneration.get()
                        try {
                            val startNs = System.nanoTime()
                            val result = render(key)
                            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                            if (key.level > 0 && cropGeneration.get() != genBefore) {
                                // Crop mode changed mid-render; discard stale bitmap rather than poisoning cache.
                                result.recycle()
                                continue
                            }
                            runCatching { result.prepareToDraw() }
                            storeRenderedBitmap(key, result)
                            if (!firstRenderDone.isCompleted) firstRenderDone.complete(Unit)
                            onRendered?.invoke()
                            maybeEnqueueDiskWrite(key, result, elapsedMs)
                        } catch (_: OutOfMemoryError) {
                            closeRenderPage()
                            tiles.evictAll(); fullPages.evictAll(); previews.evictAll()
                            latestFullPageKey.clear(); recentTileLevels.clear()
                            lastRequest = emptyList(); failed += key; failedPages += key.page; onError?.invoke()
                        } catch (_: Exception) {
                            closeRenderPage(); failed += key; failedPages += key.page; onError?.invoke()
                        }
                        maybeFlushCrops(force = false)
                    }
                }
            } finally {
                if (!firstRenderDone.isCompleted) firstRenderDone.complete(Unit)
                maybeFlushCrops(force = true)
                try { closeRenderPage() }
                finally {
                    try { renderer.close() }
                    finally {
                        previews.evictAll(); fullPages.evictAll(); tiles.evictAll()
                        latestFullPageKey.clear(); recentTileLevels.clear()
                        linksCache.evictAll()
                        tempUnlockedFile?.let { runCatching { it.delete() } }
                        dispatcher.close()
                    }
                }
            }
        }
    }

    private fun partCacheKey(page: Int, part: Int): Int = page * 5 + (part.coerceIn(-1, 3) + 1)

    private fun startDiskPipelines(handle: PdfRenderDiskCache.DocumentHandle) {
        val decodeDispatcher = Dispatchers.IO.limitedParallelism(2)
        val writeDispatcher = Dispatchers.IO.limitedParallelism(1)

        // Parallel disk hydration pipeline: decodes cached lossless PNGs completely off sPdfiumLock.
        ioScope.launch(decodeDispatcher) {
            var work: List<RenderKey> = emptyList()
            while (isActive && !closed) {
                work = diskDecodeRequests.tryReceive().getOrNull() ?: diskDecodeRequests.receive()
                var index = 0
                while (index < work.size && isActive && !closed) {
                    diskDecodeRequests.tryReceive().getOrNull()?.let { work = it; index = 0 }
                    if (index >= work.size) break
                    val key = work[index++]
                    if (isSatisfiedInMemory(key) || failed.contains(key)) continue
                    val crop = if (key.level == 0) PageCrop() else cropFor(key.page, key.part)
                    val match = handle.findBestCached(key, crop) ?: continue
                    val (matchedKey, fileName) = match
                    if (bitmap(matchedKey) != null) {
                        if (matchedKey.level > 0 && matchedKey.x == FULL_PAGE_TILE && matchedKey.y == FULL_PAGE_TILE) {
                            latestFullPageKey[partCacheKey(matchedKey.page, matchedKey.part)] = matchedKey
                        }
                        continue
                    }
                    if (!diskDecodingKeys.add(key)) continue
                    val genBefore = cropGeneration.get()
                    try {
                        val decoded = handle.loadBitmap(fileName)
                        if (decoded != null && !closed) {
                            if (matchedKey.level > 0 && cropGeneration.get() != genBefore) {
                                decoded.recycle()
                            } else {
                                runCatching { decoded.prepareToDraw() }
                                storeRenderedBitmap(matchedKey, decoded)
                                if (!firstRenderDone.isCompleted) firstRenderDone.complete(Unit)
                                onRendered?.invoke()
                            }
                        } else if (!closed) {
                            // Cache file was evicted externally; wake PDFium so it renders this key.
                            val current = lastRequest
                            if (current.isNotEmpty()) requests.trySend(current)
                        }
                    } finally {
                        diskDecodingKeys.remove(key)
                    }
                }
            }
        }

        // Single-threaded background PNG writer: never stalls PDFium or UI rendering.
        ioScope.launch(writeDispatcher) {
            for ((fileName, bmp) in diskWriteQueue) {
                if (closed) break
                runCatching { handle.storeBitmap(fileName, bmp) }
            }
        }
    }

    private fun isSatisfiedInMemory(key: RenderKey): Boolean {
        if (bitmap(key) != null) return true
        if (key.level > 0 && key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE) {
            val cached = bestFullPageEntry(key.page, key.part)
            if (cached != null) {
                if (key.exactWidth > 0) {
                    return cached.first.exactWidth > 0 && abs(cached.first.exactWidth - key.exactWidth) <= 2
                }
                if (isAcceptableFullPageLevel(cached.first.level, key.level)) {
                    return true
                }
            }
        }
        return false
    }

    private fun shouldDeferToDiskDecoder(key: RenderKey): Boolean {
        val handle = diskHandle ?: return false
        if (diskDecodingKeys.contains(key)) return true
        val crop = if (key.level == 0) PageCrop() else cropFor(key.page, key.part)
        return handle.findBestCached(key, crop) != null
    }

    private fun storeRenderedBitmap(key: RenderKey, bitmap: Bitmap) {
        if (key.level == 0) {
            previews.put(key, bitmap)
            recordCrop(key.page, bitmap)
        } else if (key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE) {
            fullPages.put(key, bitmap)
            latestFullPageKey[partCacheKey(key.page, key.part)] = key
        } else {
            tiles.put(key, bitmap)
            recordRecentTileLevel(key.page, key.part, key.level)
        }
    }

    private fun recordRecentTileLevel(page: Int, part: Int, level: Int) {
        val k = partCacheKey(page, part)
        val prev = recentTileLevels[k]
        if (prev != null && prev.contains(level)) return
        val updated = ArrayList<Int>(MAX_RECENT_TILE_LEVELS)
        if (prev != null) {
            for (v in prev) updated += v
        }
        while (updated.size >= MAX_RECENT_TILE_LEVELS) updated.removeAt(0)
        updated += level
        updated.sort()
        recentTileLevels[k] = IntArray(updated.size) { updated[it] }
    }

    private fun maybeEnqueueDiskWrite(key: RenderKey, bitmap: Bitmap, elapsedMs: Long) {
        val handle = diskHandle ?: return
        val isFullPage = key.level > 0 && key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE
        val shouldPersist = when {
            isFullPage -> elapsedMs >= DISK_CACHE_FULL_PAGE_THRESHOLD_MS ||
                abs(key.page - initialPageIndex) <= 1
            key.level == 0 -> elapsedMs >= DISK_CACHE_PREVIEW_THRESHOLD_MS
            else -> false
        }
        if (!shouldPersist) return
        val crop = if (key.level == 0) PageCrop() else cropFor(key.page, key.part)
        val fileName = handle.fileNameFor(key, crop) ?: return
        diskWriteQueue.trySend(fileName to bitmap)
    }

    private fun measureNextChunk() {
        var geometryChanged = false
        var steps = 0
        val count = pageList.size
        val deadlineNs = System.nanoTime() + MEASURE_CHUNK_BUDGET_NS
        while (nextMeasureIndex < count && steps < MEASURE_CHUNK_MAX_PAGES) {
            if (requests.tryReceive().getOrNull()?.also { requests.trySend(it) } != null) break
            if (steps > 0 && System.nanoTime() >= deadlineNs) break
            val idx = nextMeasureIndex++
            if (measuredMask.get(idx)) continue
            runCatching {
                val p = pageFor(idx)
                val actual = PageSize(p.width.toFloat().coerceAtLeast(1f), p.height.toFloat().coerceAtLeast(1f))
                val prev = pageList[idx]
                measuredMask.set(idx)
                if (abs(prev.width - actual.width) > 0.5f || abs(prev.height - actual.height) > 0.5f) {
                    pageList[idx] = actual
                    geometryChanged = true
                }
            }
            steps++
        }
        if (geometryChanged) onGeometryUpdated?.invoke()
        if (nextMeasureIndex >= count && !pagesPersisted) {
            pagesPersisted = true
            onPagesMeasured?.invoke(ArrayList(pageList))
        }
    }

    fun cropFor(page: Int, part: Int = -1): PageCrop {
        val base = if (cropEnabled) crops[page] ?: PageCrop() else PageCrop()
        return if (part in 0..3) base.quadrant(part) else base
    }
    fun hasCrop(page: Int): Boolean = crops.containsKey(page)

    fun effectivePages(): List<PageSize> {
        val snapshot = ArrayList(pageList)
        if (!cropEnabled) return snapshot
        return snapshot.mapIndexed { idx, size ->
            val c = crops[idx]
            if (c == null || !c.isCropped) size
            else PageSize((size.width * c.widthFraction).coerceAtLeast(1f), (size.height * c.heightFraction).coerceAtLeast(1f))
        }
    }

    fun setCropEnabled(enabled: Boolean) {
        if (cropEnabled == enabled) return
        cropEnabled = enabled
        cropGeneration.incrementAndGet()
        fullPages.evictAll()
        tiles.evictAll()
        latestFullPageKey.clear()
        recentTileLevels.clear()
        lastRequest = emptyList()
    }

    fun trimMemory(keepFraction: Float) {
        if (closed) return
        val clamped = keepFraction.coerceIn(0f, 1f)
        if (clamped <= 0f) {
            fullPages.evictAll()
            tiles.evictAll()
            previews.evictAll()
            latestFullPageKey.clear()
            recentTileLevels.clear()
        } else {
            fullPages.trimToSize((fullPageBudget * clamped).toInt().coerceAtLeast(0))
            tiles.trimToSize((tileBudget * clamped).toInt().coerceAtLeast(0))
            previews.trimToSize((previewBudget * clamped).toInt().coerceAtLeast(0))
        }
        lastRequest = emptyList()
    }

    private fun recordCrop(page: Int, preview: Bitmap) {
        if (crops.containsKey(page)) return
        val detected = MarginCropDetector.detect(preview)
        crops[page] = detected
        cropsDirty = true
        if (cropEnabled && detected.isCropped) {
            cropGeneration.incrementAndGet()
            fullPages.snapshot().keys.filter { it.page == page }.forEach { fullPages.remove(it) }
            tiles.snapshot().keys.filter { it.page == page }.forEach { tiles.remove(it) }
            for (part in -1..3) {
                latestFullPageKey.remove(partCacheKey(page, part))
                recentTileLevels.remove(partCacheKey(page, part))
            }
            lastRequest = emptyList()
            onCropUpdated?.invoke()
        }
    }

    private fun maybeFlushCrops(force: Boolean) {
        if (!cropsDirty) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCropFlushAt < 1500L) return
        cropsDirty = false
        lastCropFlushAt = now
        onCropsChanged?.invoke(HashMap(crops))
    }

    private fun prewarmPage(page: Int) {
        if (crops.containsKey(page)) return
        val key = RenderKey(page)
        runCatching {
            val preview = render(key)
            previews.put(key, preview)
            crops[page] = MarginCropDetector.detect(preview)
            cropsDirty = true
        }
    }

    fun bitmap(key: RenderKey): Bitmap? = when {
        key.level == 0 -> previews.get(key)
        key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE -> fullPages.get(key)
        else -> tiles.get(key)
    }

    fun bestFullPageEntry(page: Int, part: Int = -1): Pair<RenderKey, Bitmap>? {
        val k = partCacheKey(page, part)
        val key = latestFullPageKey[k] ?: return null
        val bmp = fullPages.get(key)
        if (bmp == null) {
            latestFullPageKey.remove(k, key)
            return null
        }
        return key to bmp
    }

    fun bestFullPageBitmap(page: Int, part: Int = -1): Bitmap? = bestFullPageEntry(page, part)?.second

    fun recentTileLevelsFor(page: Int, part: Int = -1): IntArray = recentTileLevels[partCacheKey(page, part)] ?: EMPTY_INT_ARRAY

    fun canUseFullPage(fullWidth: Int, fullHeight: Int): Boolean =
        fullWidth <= MAX_SINGLE_PASS_WIDTH &&
            fullHeight <= MAX_SINGLE_PASS_HEIGHT &&
            fullWidth.toLong() * fullHeight * 4L <= (fullPageBudget / 3L)

    fun cachedLinks(page: Int): List<PdfLink>? = linksCache.get(page)

    fun putCachedLinks(page: Int, links: List<PdfLink>) {
        if (!closed && page in pageList.indices) linksCache.put(page, links)
    }

    fun request(keys: List<RenderKey>) {
        if (!closed && keys != lastRequest) {
            val snapshot = ArrayList(keys)
            lastRequest = snapshot
            if (diskHandle != null) diskDecodeRequests.trySend(snapshot)
            requests.trySend(snapshot)
        }
    }

    /**
     * Immediately enqueues the initial page and immediate neighbors at screen-fitted resolution so
     * disk hydration and/or PDFium rendering start producing sharp bitmaps while ReaderActivity
     * is still inflating.
     */
    fun prewarmViewport(
        page: Int,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        continuous: Boolean,
        doublePage: Boolean = false,
        paperMode: Boolean = false,
        initialPart: Int = 0,
    ) {
        if (closed || page !in pageList.indices || viewportWidthPx <= 0 || viewportHeightPx <= 0) return
        val keys = ArrayList<RenderKey>(8)
        if (paperMode) {
            val totalSlots = pageList.size * 4
            val startSlot = (page * 4 + initialPart.coerceIn(0, 3)).coerceIn(0, totalSlots - 1)
            val slotTargets = listOfNotNull(
                startSlot,
                (startSlot + 1).takeIf { it < totalSlots },
                (startSlot - 1).takeIf { it >= 0 },
                (startSlot + 2).takeIf { it < totalSlots },
            )
            val effectiveW = viewportWidthPx.toFloat()
            val effectiveH = viewportHeightPx.toFloat()
            for (slot in slotTargets) {
                val p = slot / 4
                val part = slot % 4
                if (cropEnabled && !crops.containsKey(p)) {
                    keys += RenderKey(p)
                }
                val source = pageList[p]
                val crop = cropFor(p, part)
                val croppedW = (source.width * crop.widthFraction).coerceAtLeast(1f)
                val croppedH = (source.height * crop.heightFraction).coerceAtLeast(1f)
                val fittedScale = min(effectiveW / croppedW, effectiveH / croppedH)
                val exactW = (croppedW * fittedScale).roundToInt().coerceIn(64, MAX_SINGLE_PASS_WIDTH)
                val exactH = (croppedH * (exactW / croppedW)).roundToInt().coerceAtLeast(1)
                val level = levelForScale(exactW / croppedW)
                if (canUseFullPage(exactW, exactH)) {
                    keys += RenderKey(p, level, FULL_PAGE_TILE, FULL_PAGE_TILE, exactWidth = exactW, part = part)
                } else {
                    keys += RenderKey(p)
                }
            }
            if (keys.isNotEmpty()) request(keys)
            return
        }
        val targets = listOfNotNull(
            page,
            (page + 1).takeIf { it in pageList.indices },
            (page - 1).takeIf { it in pageList.indices },
            (page + 2).takeIf { it in pageList.indices },
        )
        val effectiveW = if (doublePage && !continuous) (viewportWidthPx / 2f).coerceAtLeast(180f) else viewportWidthPx.toFloat()
        val effectiveH = viewportHeightPx.toFloat()
        for (p in targets) {
            if (cropEnabled && !crops.containsKey(p)) {
                keys += RenderKey(p)
            }
            val source = pageList[p]
            val crop = cropFor(p)
            val croppedW = (source.width * crop.widthFraction).coerceAtLeast(1f)
            val croppedH = (source.height * crop.heightFraction).coerceAtLeast(1f)
            val fittedScale = if (continuous) {
                effectiveW / croppedW
            } else {
                min(effectiveW / croppedW, effectiveH / croppedH)
            }
            val exactW = (croppedW * fittedScale).roundToInt().coerceIn(64, MAX_SINGLE_PASS_WIDTH)
            val exactH = (croppedH * (exactW / croppedW)).roundToInt().coerceAtLeast(1)
            val level = levelForScale(exactW / croppedW)
            if (canUseFullPage(exactW, exactH)) {
                keys += RenderKey(p, level, FULL_PAGE_TILE, FULL_PAGE_TILE, exactWidth = exactW)
            } else {
                keys += RenderKey(p)
            }
        }
        if (keys.isNotEmpty()) request(keys)
    }

    fun pageFailed(page: Int) = failedPages.contains(page) || failed.contains(RenderKey(page))

    fun previewScale(page: Int): Float {
        val p = pageList[page]
        return minOf(
            360f / p.width,
            sqrt(240_000f / (p.width * p.height)),
            4096f / max(p.width, p.height),
        )
    }

    suspend fun prefetchLinksBatch(pagesToLoad: List<Int>) {
        if (closed) return
        val missing = pagesToLoad.distinct().filter { it in pageList.indices && linksCache.get(it) == null }
        if (missing.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 35) {
            for (idx in missing) {
                currentCoroutineContext().ensureActive()
                if (closed) break
                if (linksCache.get(idx) != null) continue
                val loaded = linksNative(idx)
                linksCache.put(idx, loaded)
            }
        } else {
            val loadedMap = withContext(Dispatchers.IO) {
                PdfDocumentTools.readLinksBatch(file, missing, ArrayList(pageList), pageList.size, appContext)
            }
            for ((idx, links) in loadedMap) {
                linksCache.put(idx, links)
            }
        }
    }

    suspend fun linksForPage(page: Int): List<PdfLink> {
        if (closed || page !in pageList.indices) return emptyList()
        linksCache.get(page)?.let { return it }
        val loaded = if (Build.VERSION.SDK_INT >= 35) {
            linksNative(page)
        } else {
            withContext(Dispatchers.IO) {
                PdfDocumentTools.readLinks(file, page, pageList[page], pageList.size, appContext)
            }
        }
        linksCache.put(page, loaded)
        return loaded
    }

    @RequiresApi(35)
    private fun extractNativeLinksFromOpenPage(page: Int, p: PdfRenderer.Page): List<PdfLink> {
        val out = ArrayList<PdfLink>()
        runCatching { p.gotoLinks }.getOrDefault(emptyList()).forEach { gotoLink ->
            val destPage = gotoLink.destination.pageNumber
            if (destPage in pageList.indices) {
                gotoLink.bounds.forEach { rect ->
                    if (rect.width() > 0f && rect.height() > 0f) {
                        out += PdfLink(page, RectF(rect), PdfLinkTarget.InternalPage(destPage))
                    }
                }
            }
        }
        runCatching { p.linkContents }.getOrDefault(emptyList()).forEach { uriLink ->
            val uri = uriLink.uri.toString()
            if (isSafeExternalLinkUri(uri)) {
                uriLink.bounds.forEach { rect ->
                    if (rect.width() > 0f && rect.height() > 0f) {
                        out += PdfLink(page, RectF(rect), PdfLinkTarget.ExternalUri(uri))
                    }
                }
            }
        }
        return out
    }

    @RequiresApi(35)
    private suspend fun linksNative(page: Int): List<PdfLink> = try {
        withContext(dispatcher) {
            if (closed) return@withContext emptyList()
            linksCache.get(page)?.let { return@withContext it }
            val p = pageFor(page)
            extractNativeLinksFromOpenPage(page, p)
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        emptyList()
    }

    suspend fun searchText(query: String, onBatch: (List<PdfSearchMatch>) -> Unit = {}): List<PdfSearchMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || closed) return emptyList()
        return if (Build.VERSION.SDK_INT >= 35) {
            searchNative(trimmed, onBatch)
        } else {
            PdfDocumentTools.searchText(file, ArrayList(pageList), trimmed, appContext, onBatch)
        }
    }

    suspend fun selectWordAt(page: Int, point: PointF): PdfSelection? {
        if (closed || page !in pageList.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, point, point)
        } else {
            PdfDocumentTools.selectWordAt(file, page, pageList[page], point, appContext)
        }
    }

    suspend fun selectRange(page: Int, start: PointF, end: PointF): PdfSelection? {
        if (closed || page !in pageList.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, start, end)
        } else {
            PdfDocumentTools.selectRange(file, page, pageList[page], start, end, appContext)
        }
    }

    @RequiresApi(35)
    private suspend fun searchNative(query: String, onBatch: (List<PdfSearchMatch>) -> Unit): List<PdfSearchMatch> = try {
        withContext(dispatcher) {
            if (closed) return@withContext emptyList()
            val matches = ArrayList<PdfSearchMatch>()
            var dirty = false
            for (index in pageList.indices) {
                ensureActive()
                if (closed) break
                val pageMatches = runCatching { pageFor(index).searchText(query) }.getOrDefault(emptyList())
                for (match in pageMatches) {
                    val rects = match.bounds.filter { it.width() > 0f && it.height() > 0f }
                    if (rects.isNotEmpty()) {
                        matches += PdfSearchMatch(index, rects)
                        dirty = true
                    }
                }
                if (dirty && (index % 10 == 0 || index == pageList.lastIndex)) {
                    onBatch(matches.toList())
                    dirty = false
                }
                // Yield periodically so interactive scrolling/zooming can render between search pages.
                if (index % 4 == 3) yield()
            }
            matches
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        emptyList()
    }

    @RequiresApi(35)
    private suspend fun selectNative(page: Int, start: PointF, end: PointF): PdfSelection? = try {
        withContext(dispatcher) {
            if (closed) return@withContext null
            val p = pageFor(page)
            val s = SelectionBoundary(Point(start.x.roundToInt().coerceIn(0, p.width), start.y.roundToInt().coerceAtLeast(0).coerceAtMost(p.height)))
            val e = SelectionBoundary(Point(end.x.roundToInt().coerceAtLeast(0).coerceAtMost(p.width), end.y.roundToInt().coerceAtLeast(0).coerceAtMost(p.height)))
            val result = runCatching { p.selectContent(s, e) }.getOrNull() ?: return@withContext null
            val contents = result.selectedTextContents
            val text = contents.joinToString("\n") { it.text }.trim()
            val bounds = contents.flatMap { it.bounds }.filter { it.width() > 0f && it.height() > 0f }
            if (text.isEmpty() || bounds.isEmpty()) return@withContext null
            val startPt = result.start.point?.let { PointF(it.x.toFloat(), it.y.toFloat()) }
                ?: PointF(bounds.first().left, bounds.first().bottom)
            val endPt = result.stop.point?.let { PointF(it.x.toFloat(), it.y.toFloat()) }
                ?: PointF(bounds.last().right, bounds.last().bottom)
            PdfSelection(page, text, bounds, startPt, endPt)
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        null
    }

    private fun closeRenderPage() {
        val page = renderPage
        renderPage = null; renderPageIndex = -1
        page?.close()
    }

    private fun pageFor(index: Int): PdfRenderer.Page {
        if (renderPageIndex != index) {
            closeRenderPage()
            renderPage = renderer.openPage(index)
            renderPageIndex = index
            if (!measuredMask.get(index)) {
                val opened = requireNotNull(renderPage)
                val actual = PageSize(opened.width.toFloat().coerceAtLeast(1f), opened.height.toFloat().coerceAtLeast(1f))
                val prev = pageList[index]
                measuredMask.set(index)
                if (abs(prev.width - actual.width) > 0.5f || abs(prev.height - actual.height) > 0.5f) {
                    pageList[index] = actual
                    onGeometryUpdated?.invoke()
                }
            }
        }
        return requireNotNull(renderPage)
    }

    private fun render(key: RenderKey): Bitmap {
        val openedPage = pageFor(key.page)
        val size = pageList[key.page]
        val isPreview = key.level == 0
        val isFullPage = !isPreview && key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE
        val crop = if (isPreview) PageCrop() else cropFor(key.page, key.part)
        val sourceW = (size.width * crop.widthFraction).coerceAtLeast(1f)
        val sourceH = (size.height * crop.heightFraction).coerceAtLeast(1f)
        val originX = size.width * crop.left
        val originY = size.height * crop.top
        val scale = when {
            isPreview -> previewScale(key.page)
            isFullPage && key.exactWidth > 0 -> key.exactWidth.toFloat() / sourceW
            else -> scaleForLevel(key.level)
        }
        val fullWidth = if (isFullPage && key.exactWidth > 0) key.exactWidth else ceil(sourceW * scale).toInt().coerceAtLeast(1)
        val fullHeight = if (isFullPage && key.exactWidth > 0) (sourceH * scale).roundToInt().coerceAtLeast(1) else ceil(sourceH * scale).toInt().coerceAtLeast(1)
        val x = if (isPreview || isFullPage) 0 else key.x * TILE
        val y = if (isPreview || isFullPage) 0 else key.y * TILE
        val width = if (isPreview || isFullPage) fullWidth else min(TILE, fullWidth - x)
        val height = if (isPreview || isFullPage) fullHeight else min(TILE, fullHeight - y)
        require(width > 0 && height > 0)
        val bitmap = createBitmap(width, height)
        bitmap.eraseColor(Color.WHITE)
        try {
            // Adjacent tiles reuse the native page's parsed content and decoded-image cache.
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(-(originX * scale + x.toFloat()), -(originY * scale + y.toFloat()))
            }
            if (Build.VERSION.SDK_INT >= 35) {
                val params = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                    .setRenderFlags(RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS)
                    .build()
                openedPage.render(bitmap, null, matrix, params)
            } else {
                openedPage.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        } catch (error: Throwable) { bitmap.recycle(); throw error }
        // Piggyback native link extraction on API 35+ while openedPage is already hot in PDFium.
        if (Build.VERSION.SDK_INT >= 35 && linksCache.get(key.page) == null) {
            runCatching {
                linksCache.put(key.page, extractNativeLinksFromOpenPage(key.page, openedPage))
            }
        }
        return bitmap
    }

    override fun close() {
        if (closed) return
        closed = true
        onRendered = null; onCropUpdated = null; onGeometryUpdated = null; onError = null
        diskWriteQueue.close()
        ioScope.cancel()
        scope.cancel()
    }

    internal data class CacheBudgets(
        val totalBytes: Int,
        val previewBytes: Int,
        val fullPageBytes: Int,
        val tileBytes: Int,
    )

    companion object {
        const val TILE = 768
        const val FULL_PAGE_TILE = -1
        const val MAX_SINGLE_PASS_WIDTH = 2048
        const val MAX_SINGLE_PASS_HEIGHT = 3072
        const val LAZY_OPEN_THRESHOLD = 24
        private const val MAX_RECENT_TILE_LEVELS = 4
        private val EMPTY_INT_ARRAY = IntArray(0)
        private const val PAGE_IDLE_KEEPALIVE_MS = 2500L
        private const val MEASURE_IDLE_DELAY_MS = 250L
        private const val MEASURE_CHUNK_MAX_PAGES = 4
        private const val MEASURE_CHUNK_BUDGET_NS = 12_000_000L
        private const val DISK_CACHE_FULL_PAGE_THRESHOLD_MS = 25L
        private const val DISK_CACHE_PREVIEW_THRESHOLD_MS = 15L

        internal fun computeCacheBudgets(maxMemoryBytes: Long): CacheBudgets {
            val total = (maxMemoryBytes / 3L)
                .coerceIn(32L * 1024L * 1024L, 160L * 1024L * 1024L)
            // Use 64-bit Long arithmetic to avoid 32-bit signed Int overflow on largeHeap devices.
            // Dedicated fullPage vs tile pools guarantee zoomed tile panning can never evict full-page
            // base bitmaps (and vice versa).
            val preview = ((total * 10L) / 100L).coerceAtLeast(3L * 1024L * 1024L)
            val fullPage = ((total * 55L) / 100L).coerceAtLeast(16L * 1024L * 1024L)
            val tile = (total - preview - fullPage).coerceAtLeast(12L * 1024L * 1024L)
            return CacheBudgets(
                totalBytes = (preview + fullPage + tile).toInt(),
                previewBytes = preview.toInt(),
                fullPageBytes = fullPage.toInt(),
                tileBytes = tile.toInt(),
            )
        }

        // 1/8-octave density buckets (~9% max linear step, vs ~19% for 1/4-octave) keep math/code
        // razor sharp while cutting oversampled pixel fill-rate and RAM usage by ~20–30%.
        fun levelForScale(scale: Float): Int =
            (ceil(log2(scale.toDouble().coerceAtLeast(1e-9)) * 8.0).toInt() + 256).coerceAtLeast(1)

        fun scaleForLevel(level: Int): Float =
            2.0.pow((level - 256) / 8.0).toFloat()

        /**
         * Returns true when a cached full-page bitmap at [cachedLevel] is already crisp enough for
         * [targetLevel] (within -1..+2 1/8-octave buckets, i.e., ~92%–119% scale), avoiding
         * redundant PDFium re-renders from minor cutout/inset/orientation deltas.
         */
        fun isAcceptableFullPageLevel(cachedLevel: Int, targetLevel: Int): Boolean =
            cachedLevel in (targetLevel - 1)..(targetLevel + 2)

        suspend fun open(
            file: File,
            context: Context? = null,
            initialPage: Int = 0,
            cropMargins: Boolean = false,
            cachedPages: List<PageSize>? = null,
            cachedCrops: Map<Int, PageCrop> = emptyMap(),
            diskCache: PdfRenderDiskCache? = null,
            password: String? = null,
            onPagesMeasured: ((List<PageSize>) -> Unit)? = null,
            onCropsChanged: ((Map<Int, PageCrop>) -> Unit)? = null,
        ): PdfEngine {
            val dispatcher = Executors.newSingleThreadExecutor { task ->
                Thread(task, "pdf-render").apply { priority = (Thread.NORM_PRIORITY + 1).coerceAtMost(Thread.MAX_PRIORITY) }
            }.asCoroutineDispatcher()
            var created: PdfEngine? = null
            var tempUnlocked: File? = null
            try {
                val result = coroutineScope {
                    val fileLen = file.length()
                    val fileMtime = file.lastModified()
                    val diskHandleDeferred = if (diskCache != null && password == null) {
                        async(Dispatchers.IO) { diskCache.openDocument(file) }
                    } else null
                    val engine = withContext(dispatcher) {
                        val (openFile, renderer) = openPlatformRenderer(file, password, context).also { (unlocked, _) ->
                            if (unlocked != null) tempUnlocked = unlocked
                        }
                        try {
                            val count = renderer.pageCount
                            require(count > 0) { "This PDF has no pages." }
                            val safeInitial = initialPage.coerceIn(0, count - 1)
                            val mask = BitSet(count)
                            val pages: List<PageSize> = when {
                                cachedPages != null && cachedPages.size == count -> {
                                    mask.set(0, count)
                                    cachedPages
                                }
                                count <= LAZY_OPEN_THRESHOLD -> {
                                    val measured = List(count) { index ->
                                        ensureActive()
                                        renderer.openPage(index).use {
                                            PageSize(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f))
                                        }
                                    }
                                    mask.set(0, count)
                                    onPagesMeasured?.invoke(measured)
                                    measured
                                }
                                else -> {
                                    // Instant open for large books: measure only initialPage and immediate neighbors
                                    // and let the background render loop refine the rest when idle.
                                    val window = linkedSetOf(safeInitial, 0)
                                    for (delta in -1..1) {
                                        val idx = (safeInitial + delta).coerceIn(0, count - 1)
                                        window += idx
                                    }
                                    val measuredWindow = HashMap<Int, PageSize>(window.size)
                                    for (idx in window) {
                                        ensureActive()
                                        measuredWindow[idx] = renderer.openPage(idx).use {
                                            PageSize(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f))
                                        }
                                        mask.set(idx)
                                    }
                                    val fallback = measuredWindow[safeInitial] ?: PageSize(612f, 792f)
                                    List(count) { idx -> measuredWindow[idx] ?: fallback }
                                }
                            }
                            val handle = diskHandleDeferred?.await()
                            PdfEngine(
                                file = openFile ?: file,
                                fileLength = fileLen,
                                fileLastModified = fileMtime,
                                appContext = context?.applicationContext,
                                renderer = renderer,
                                initialPages = pages,
                                measuredMask = mask,
                                dispatcher = dispatcher,
                                initialPageIndex = safeInitial,
                                initialCropEnabled = cropMargins,
                                initialCrops = cachedCrops,
                                diskHandle = handle,
                                tempUnlockedFile = openFile,
                                onPagesMeasured = onPagesMeasured,
                                onCropsChanged = onCropsChanged,
                            ).also { engine ->
                                created = engine
                                if (cropMargins && pages.isNotEmpty()) {
                                    engine.prewarmPage(safeInitial)
                                }
                            }
                        } catch (e: Throwable) { renderer.close(); throw e }
                    }
                    engine
                }
                created = null
                return result
            } catch (e: Throwable) {
                val orphan = created
                if (orphan != null) orphan.close() else {
                    tempUnlocked?.let { runCatching { it.delete() } }
                    dispatcher.close()
                }
                throw e
            }
        }

        private fun openPlatformRenderer(file: File, password: String?, context: Context?): Pair<File?, PdfRenderer> {
            if (password != null && Build.VERSION.SDK_INT >= 35) {
                val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val params = LoadParams.Builder().setPassword(password).build()
                val renderer = try {
                    PdfRenderer(descriptor, params)
                } catch (e: Exception) {
                    descriptor.close()
                    throw e
                }
                return null to renderer
            }
            if (password != null) {
                // Pre-Android 15 fallback: attempt in-session decryption via PDFBox into an ephemeral cache file.
                val unlockedDir = File(context?.cacheDir ?: file.parentFile, "pdf_unlocked").apply { mkdirs() }
                val unlocked = File(unlockedDir, "u_${System.nanoTime()}.pdf")
                try {
                    PdfDocumentTools.ensureInitialized(context)
                    com.tom_roush.pdfbox.pdmodel.PDDocument.load(file, password).use { doc ->
                        doc.isAllSecurityToBeRemoved = true
                        doc.save(unlocked)
                    }
                    val descriptor = ParcelFileDescriptor.open(unlocked, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
                    return unlocked to renderer
                } catch (e: Throwable) {
                    unlocked.delete()
                    if (e is SecurityException) throw e
                    throw SecurityException("Incorrect password or unsupported PDF encryption.", e)
                }
            }
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
            return null to renderer
        }
    }
}
