package app.dandelion.reader.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import app.dandelion.reader.data.ReadingMode
import kotlin.math.*

/** Native gesture surface: continuous document coordinates and fitted, snapping horizontal pages. */
class PdfReaderView(context: Context) : View(context) {
    private enum class Handle { NONE, START, END }

    private var engine: PdfEngine? = null
    private var geometry: ReadingGeometry? = null
    private var mode = ReadingMode.CONTINUOUS
    private var cropMargins = false
    private var anchor = ReadingAnchor(0)
    private var bookPage = 0
    private var x = 0.0
    private var y = 0.0
    var zoom = 1f; private set
    val readingMode: ReadingMode get() = mode
    private var lastProgressAt = 0L
    private var multiTouch = false
    private var touching = false
    private var pendingCropRebuild = false
    private var flung = false
    private var gesturePage = 0
    private var draggingHandle = Handle.NONE
    private var searchMatches: List<PdfSearchMatch> = emptyList()
    private var activeMatchIndex = -1
    private var selection: PdfSelection? = null
    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val errorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics); textAlign = Paint.Align.CENTER }
    private val matchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(80, 215, 199, 158) }
    private val activeMatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(130, 200, 217, 193) }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 200, 217, 193) }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 217, 193) }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(13, 16, 17); style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val destination = RectF()
    private val previewSrc = Rect()
    private val highlightRect = RectF()
    private val drawRequests = ArrayList<RenderKey>(48)
    private val seenRequests = HashSet<RenderKey>(64)
    private val rendered: () -> Unit = { postInvalidateOnAnimation() }
    private val cropUpdated: () -> Unit = { post { applyCropUpdate() } }
    var onTap: (() -> Unit)? = null
    var onPosition: ((ReadingAnchor, Int, Boolean) -> Unit)? = null
    var onLongPressPage: ((Int, PointF) -> Unit)? = null
    var onDragSelection: ((Int, PointF, PointF) -> Unit)? = null
    var onSelectionCleared: (() -> Unit)? = null

    init {
        setBackgroundColor(Color.rgb(9, 11, 12))
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun bind(document: PdfEngine, initial: ReadingAnchor, readingMode: ReadingMode, crop: Boolean = false) {
        if (engine === document) {
            setCropMargins(crop)
            return
        }
        engine?.let {
            if (it.onRendered === rendered) it.onRendered = null
            if (it.onCropUpdated === cropUpdated) it.onCropUpdated = null
        }
        engine = document
        cropMargins = crop
        document.setCropEnabled(crop)
        document.onRendered = rendered
        document.onCropUpdated = cropUpdated
        anchor = initial.copy(page = initial.page.coerceIn(document.pages.indices), fraction = initial.fraction.coerceIn(0f, 1f))
        mode = readingMode
        bookPage = anchor.page
        contentDescription = "Page ${anchor.page + 1} of ${document.pages.size}"
        rebuild()
    }

    fun setCropMargins(enabled: Boolean) {
        if (cropMargins == enabled) return
        cropMargins = enabled
        val document = engine ?: return
        val current = position()
        anchor = if (mode == ReadingMode.BOOK && current.page == anchor.page) anchor else current
        document.setCropEnabled(enabled)
        rebuild(keepZoom = false)
    }

    fun setReadingMode(value: ReadingMode) {
        if (mode == value) return
        val current = position()
        anchor = if (mode == ReadingMode.BOOK && current.page == anchor.page) anchor else current
        mode = value
        bookPage = anchor.page
        resetMotion(); rebuild(); report(true)
    }

    fun setSearchResults(matches: List<PdfSearchMatch>, activeIndex: Int) {
        searchMatches = matches
        activeMatchIndex = activeIndex
        invalidate()
    }

    fun setSelection(value: PdfSelection?) {
        selection = value
        if (value == null) draggingHandle = Handle.NONE
        invalidate()
    }

    fun jumpTo(page: Int, animate: Boolean = false) {
        val g = geometry ?: return
        anchor = ReadingAnchor(page.coerceIn(g.rects.indices))
        if (animate && mode == ReadingMode.BOOK && zoom == 1f) animateToPage(anchor.page)
        else { resetMotion(); bookPage = anchor.page; zoom = 1f; restoreAnchor(); report(true); invalidate() }
    }

    fun jumpToMatch(match: PdfSearchMatch) {
        val document = engine ?: return
        val g = geometry ?: return
        val page = match.page.coerceIn(g.rects.indices)
        val fraction = if (mode == ReadingMode.CONTINUOUS && match.bounds.isNotEmpty()) {
            val crop = document.cropFor(page)
            val source = document.pages[page]
            val targetY = match.bounds.first().centerY()
            val normalizedInCrop = ((targetY - source.height * crop.top) / (source.height * crop.heightFraction)).coerceIn(0f, 1f)
            val rect = g.rects[page]
            val lead = if (rect.height > 0f) (height * 0.25f) / rect.height else 0f
            (normalizedInCrop - lead).coerceIn(0f, 1f)
        } else 0f
        anchor = ReadingAnchor(page, fraction)
        resetMotion()
        bookPage = page
        zoom = 1f
        restoreAnchor()
        report(true)
        invalidate()
    }

    fun position(): ReadingAnchor = geometry?.anchor(x, y, zoom, bookPage) ?: anchor
    fun savePosition() { report(true) }

    private fun resetMotion() { scroller.forceFinished(true); zoomAnimator?.cancel() }

    private fun applyCropUpdate() {
        if (!cropMargins || engine == null) return
        if (touching || pinching || !scroller.isFinished || zoom > 1.001f) {
            pendingCropRebuild = true
            return
        }
        pendingCropRebuild = false
        val current = position()
        anchor = if (mode == ReadingMode.BOOK) ReadingAnchor(bookPage) else current
        rebuild(keepZoom = false)
    }

    private fun rebuild(keepZoom: Boolean = false) {
        val document = engine ?: return
        if (width <= 0 || height <= 0) return
        val effective = document.effectivePages()
        geometry = ReadingGeometry(effective, width.toFloat(), height.toFloat(), mode, 4 * resources.displayMetrics.density)
        if (!keepZoom) zoom = 1f
        restoreAnchor()
        invalidate()
    }

    private fun restoreAnchor() {
        val g = geometry ?: return
        if (mode == ReadingMode.CONTINUOUS) { x = 0.0; y = g.scrollFor(anchor) }
        else { x = g.scrollFor(anchor); y = 0.0 }
        clamp()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw > 0 && oldh > 0 && geometry != null) anchor = position()
        resetMotion(); rebuild()
    }

    private fun clamp(paging: Boolean = false) {
        val g = geometry ?: return
        if (mode == ReadingMode.CONTINUOUS) {
            x = x.coerceIn(0.0, (width * (zoom - 1)).toDouble().coerceAtLeast(0.0))
            y = y.coerceIn(0.0, (g.documentHeight * zoom - height).coerceAtLeast(0.0))
        } else if (paging && zoom <= 1.001f) {
            x = x.coerceIn(0.0, g.rects.lastIndex * width.toDouble()); y = 0.0
        } else {
            val rect = g.rects[bookPage.coerceIn(g.rects.indices)]
            x = ReadingGeometry.clampAxis(x, rect.left * zoom, rect.width.toDouble() * zoom, width.toFloat())
            y = ReadingGeometry.clampAxis(y, rect.top * zoom, rect.height.toDouble() * zoom, height.toFloat())
        }
    }

    private fun enqueueRender(key: RenderKey) {
        if (seenRequests.add(key)) drawRequests += key
    }

    private fun pageRectToView(page: Int, sourceRect: RectF, pageLeft: Float, pageTop: Float, pageW: Float, pageH: Float, out: RectF) {
        val document = engine ?: return
        val source = document.pages[page]
        val crop = document.cropFor(page)
        val cropOriginX = source.width * crop.left
        val cropOriginY = source.height * crop.top
        val cropW = (source.width * crop.widthFraction).coerceAtLeast(1f)
        val cropH = (source.height * crop.heightFraction).coerceAtLeast(1f)
        out.set(
            pageLeft + ((sourceRect.left - cropOriginX) / cropW) * pageW,
            pageTop + ((sourceRect.top - cropOriginY) / cropH) * pageH,
            pageLeft + ((sourceRect.right - cropOriginX) / cropW) * pageW,
            pageTop + ((sourceRect.bottom - cropOriginY) / cropH) * pageH,
        )
    }

    private fun pagePointToView(page: Int, pt: PointF): PointF? {
        val document = engine ?: return null
        val g = geometry ?: return null
        if (page !in g.rects.indices) return null
        val rect = g.rects[page]
        val left = (rect.left * zoom - x).toFloat()
        val top = (rect.top * zoom - y).toFloat()
        val w = rect.width * zoom
        val h = rect.height * zoom
        val source = document.pages[page]
        val crop = document.cropFor(page)
        val vx = left + ((pt.x - source.width * crop.left) / (source.width * crop.widthFraction)) * w
        val vy = top + ((pt.y - source.height * crop.top) / (source.height * crop.heightFraction)) * h
        return PointF(vx, vy)
    }

    private fun viewToPage(vx: Float, vy: Float): Pair<Int, PointF>? {
        val document = engine ?: return null
        val g = geometry ?: return null
        val first = if (mode == ReadingMode.CONTINUOUS) g.pageAt(y / zoom) else bookPage.coerceIn(g.rects.indices)
        val last = if (mode == ReadingMode.CONTINUOUS) g.pageAt((y + height) / zoom) else first
        for (page in first..last) {
            val rect = g.rects[page]
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val w = rect.width * zoom
            val h = rect.height * zoom
            if (vx >= left && vx <= left + w && vy >= top && vy <= top + h) {
                val source = document.pages[page]
                val crop = document.cropFor(page)
                val px = (source.width * (crop.left + ((vx - left) / w) * crop.widthFraction)).coerceIn(0f, source.width)
                val py = (source.height * (crop.top + ((vy - top) / h) * crop.heightFraction)).coerceIn(0f, source.height)
                return page to PointF(px, py)
            }
        }
        return null
    }

    private fun viewToSpecificPage(page: Int, vx: Float, vy: Float): PointF? {
        val document = engine ?: return null
        val g = geometry ?: return null
        if (page !in g.rects.indices) return null
        val rect = g.rects[page]
        val left = (rect.left * zoom - x).toFloat()
        val top = (rect.top * zoom - y).toFloat()
        val w = rect.width * zoom
        val h = rect.height * zoom
        val source = document.pages[page]
        val crop = document.cropFor(page)
        val px = (source.width * (crop.left + ((vx - left) / w) * crop.widthFraction)).coerceIn(0f, source.width)
        val py = (source.height * (crop.top + ((vy - top) / h) * crop.heightFraction)).coerceIn(0f, source.height)
        return PointF(px, py)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val document = engine ?: return
        val g = geometry ?: return
        val first = if (mode == ReadingMode.CONTINUOUS) g.pageAt(y / zoom) else (x / (width * zoom)).toInt().coerceIn(g.rects.indices)
        val last = if (mode == ReadingMode.CONTINUOUS) g.pageAt((y + height) / zoom) else min(g.rects.lastIndex, first + 1)
        drawRequests.clear()
        seenRequests.clear()
        // Paint previews first so a newly visible page immediately has content while sharp tiles finish.
        for (page in first..last) enqueueRender(RenderKey(page))
        val cornerRadius = 2f * resources.displayMetrics.density
        for (page in first..last) {
            val rect = g.rects[page]
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val w = rect.width * zoom
            val h = rect.height * zoom
            if (left >= width || left + w <= 0 || top >= height || top + h <= 0) continue
            destination.set(left, top, left + w, top + h)
            canvas.drawRect(destination, pagePaint)
            val crop = document.cropFor(page)
            document.bitmap(RenderKey(page))?.let { preview ->
                previewSrc.set(
                    floor(preview.width * crop.left).toInt().coerceIn(0, preview.width - 1),
                    floor(preview.height * crop.top).toInt().coerceIn(0, preview.height - 1),
                    ceil(preview.width * crop.right).toInt().coerceIn(1, preview.width),
                    ceil(preview.height * crop.bottom).toInt().coerceIn(1, preview.height),
                )
                canvas.drawBitmap(preview, previewSrc, destination, paint)
            }
            if (document.pageFailed(page)) canvas.drawText("Unable to render page ${page + 1}", left + w / 2, top + min(h / 2, height / 2f), errorPaint)
            val source = document.pages[page]
            val croppedSourceW = (source.width * crop.widthFraction).coerceAtLeast(1f)
            val croppedSourceH = (source.height * crop.heightFraction).coerceAtLeast(1f)
            val actualScale = w / croppedSourceW
            val quality = min(1f, sqrt(document.tileBudget / (width.toFloat() * height * 4f * 1.8f)))
            val level = PdfEngine.levelForScale(actualScale * quality)
            val renderScale = PdfEngine.scaleForLevel(level)
            val fullW = ceil(croppedSourceW * renderScale).toInt().coerceAtLeast(1)
            val fullH = ceil(croppedSourceH * renderScale).toInt().coerceAtLeast(1)
            val tileDisplaySize = PdfEngine.TILE * actualScale / renderScale
            val startX = floor(max(0f, -left) / tileDisplaySize).toInt()
            val endX = floor((min(w, width - left) - .01f) / tileDisplaySize).toInt().coerceAtMost((fullW - 1) / PdfEngine.TILE)
            val startY = floor(max(0f, -top) / tileDisplaySize).toInt()
            val endY = floor((min(h, height - top) - .01f) / tileDisplaySize).toInt().coerceAtMost((fullH - 1) / PdfEngine.TILE)
            for (ty in startY..endY) for (tx in startX..endX) {
                val key = RenderKey(page, level, tx, ty)
                enqueueRender(key)
                document.bitmap(key)?.let { bitmap ->
                    val tileLeft = left + tx * tileDisplaySize
                    val tileTop = top + ty * tileDisplaySize
                    destination.set(tileLeft, tileTop, tileLeft + bitmap.width * actualScale / renderScale, tileTop + bitmap.height * actualScale / renderScale)
                    canvas.drawBitmap(bitmap, null, destination, paint)
                }
            }
            // Draw search highlights for this page.
            if (searchMatches.isNotEmpty()) {
                for (i in searchMatches.indices) {
                    val match = searchMatches[i]
                    if (match.page != page) continue
                    val p = if (i == activeMatchIndex) activeMatchPaint else matchPaint
                    for (bound in match.bounds) {
                        pageRectToView(page, bound, left, top, w, h, highlightRect)
                        if (highlightRect.right > left && highlightRect.left < left + w &&
                            highlightRect.bottom > top && highlightRect.top < top + h
                        ) {
                            canvas.drawRoundRect(highlightRect, cornerRadius, cornerRadius, p)
                        }
                    }
                }
            }
            // Draw active text selection + draggable handles.
            val activeSelection = selection
            if (activeSelection != null && activeSelection.page == page) {
                for (bound in activeSelection.bounds) {
                    pageRectToView(page, bound, left, top, w, h, highlightRect)
                    canvas.drawRoundRect(highlightRect, cornerRadius, cornerRadius, selectionPaint)
                }
                val handleRadius = 8f * resources.displayMetrics.density
                pagePointToView(page, activeSelection.start)?.let { pt ->
                    canvas.drawCircle(pt.x, pt.y + handleRadius * 0.8f, handleRadius, handlePaint)
                    canvas.drawCircle(pt.x, pt.y + handleRadius * 0.8f, handleRadius, handleStrokePaint)
                }
                pagePointToView(page, activeSelection.end)?.let { pt ->
                    canvas.drawCircle(pt.x, pt.y + handleRadius * 0.8f, handleRadius, handlePaint)
                    canvas.drawCircle(pt.x, pt.y + handleRadius * 0.8f, handleRadius, handleStrokePaint)
                }
            }
        }
        // Nearby low-cost page previews bridge even fast flings; no bitmap per page is retained.
        for (distance in 1..3) {
            if (last + distance < g.rects.size) enqueueRender(RenderKey(last + distance))
            if (first - distance >= 0) enqueueRender(RenderKey(first - distance))
        }
        document.request(drawRequests)
    }

    private fun hitHandle(vx: Float, vy: Float): Handle {
        val activeSelection = selection ?: return Handle.NONE
        val radius = 8f * resources.displayMetrics.density
        val hitSlop = 30f * resources.displayMetrics.density
        val startPt = pagePointToView(activeSelection.page, activeSelection.start)
        val endPt = pagePointToView(activeSelection.page, activeSelection.end)
        val dStart = startPt?.let { hypot(vx - it.x, vy - (it.y + radius * 0.8f)) } ?: Float.MAX_VALUE
        val dEnd = endPt?.let { hypot(vx - it.x, vy - (it.y + radius * 0.8f)) } ?: Float.MAX_VALUE
        return when {
            dStart <= hitSlop && dStart <= dEnd -> Handle.START
            dEnd <= hitSlop -> Handle.END
            else -> Handle.NONE
        }
    }

    private var pinchFirst = -1
    private var pinchSecond = -1
    private var pinchSpan = 0f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f
    private val pinching get() = pinchFirst >= 0 && pinchSecond >= 0

    // Track pointer IDs directly: ScaleGestureDetector ends below a physical minimum span,
    // which can leave a shrinking document above its fitted zoom even as fingers move together.
    private fun beginPinch(event: MotionEvent, excluding: Int = -1) {
        val indices = (0 until event.pointerCount).filter { it != excluding }
        if (indices.size < 2) { finishPinch(); return }
        resetMotion(); multiTouch = true
        if (mode == ReadingMode.BOOK && zoom <= 1.001f && width > 0) {
            bookPage = (x / width).roundToInt().coerceIn(0, (geometry?.rects?.size ?: 1) - 1)
            x = bookPage * width.toDouble(); y = 0.0; gesturePage = bookPage
        }
        val a = indices[0]; val b = indices[1]
        pinchFirst = event.getPointerId(a); pinchSecond = event.getPointerId(b)
        pinchFocusX = (event.getX(a) + event.getX(b)) / 2
        pinchFocusY = (event.getY(a) + event.getY(b)) / 2
        pinchSpan = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b))
    }

    private fun movePinch(event: MotionEvent) {
        val a = event.findPointerIndex(pinchFirst); val b = event.findPointerIndex(pinchSecond)
        if (a < 0 || b < 0) { beginPinch(event); return }
        val focusX = (event.getX(a) + event.getX(b)) / 2
        val focusY = (event.getY(a) + event.getY(b)) / 2
        val span = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b))
        if (pinchSpan > 1f && span > 1f)
            applyZoom((zoom * span / pinchSpan).coerceIn(1f, 6f), focusX, focusY, pinchFocusX, pinchFocusY)
        pinchSpan = span; pinchFocusX = focusX; pinchFocusY = focusY
    }

    private fun finishPinch() {
        if (!pinching) return
        pinchFirst = -1; pinchSecond = -1
        if (zoom < 1.025f) applyZoom(1f, pinchFocusX, pinchFocusY)
        clamp(); report(true); invalidate()
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (selection != null) {
                selection = null
                onSelectionCleared?.invoke()
                invalidate()
                return true
            }
            performClick()
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (multiTouch || pinching || draggingHandle != Handle.NONE) return
            val hit = viewToPage(e.x, e.y) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPressPage?.invoke(hit.first, hit.second)
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (zoom > 1.025f) 1f else 2.5f
            if (!ValueAnimator.areAnimatorsEnabled()) { applyZoom(target, e.x, e.y); report(true) }
            else {
                val start = zoom
                zoomAnimator = ValueAnimator.ofFloat(start, target).apply {
                    duration = 180
                    addUpdateListener { applyZoom(it.animatedValue as Float, e.x, e.y) }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) { report(true) }
                    })
                    start()
                }
            }
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (pinching || multiTouch || draggingHandle != Handle.NONE) return true
            if (mode == ReadingMode.CONTINUOUS || zoom > 1.001f) { x += distanceX; y += distanceY; clamp() }
            else if (e1 != null && abs(e2.x - e1.x) > abs(e2.y - e1.y)) { x += distanceX; clamp(paging = true) }
            report(false); postInvalidateOnAnimation(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (multiTouch || pinching || draggingHandle != Handle.NONE) return true
            if (mode == ReadingMode.BOOK && zoom <= 1.001f && abs(velocityX) <= abs(velocityY)) return false
            flung = true
            if (mode == ReadingMode.BOOK && zoom <= 1.001f) {
                val direction = if (velocityX < 0) 1 else -1
                animateToPage(gesturePage + direction)
            } else {
                val g = geometry ?: return true
                val minX: Int; val maxX: Int; val minY: Int; val maxY: Int
                if (mode == ReadingMode.CONTINUOUS) {
                    minX = 0; maxX = (width * (zoom - 1)).toInt().coerceAtLeast(0)
                    minY = 0; maxY = (g.documentHeight * zoom - height).toInt().coerceAtLeast(0)
                } else {
                    val rect = g.rects[bookPage.coerceIn(g.rects.indices)]
                    minX = ReadingGeometry.clampAxis(Double.NEGATIVE_INFINITY, rect.left * zoom, rect.width.toDouble() * zoom, width.toFloat()).roundToInt()
                    maxX = ReadingGeometry.clampAxis(Double.POSITIVE_INFINITY, rect.left * zoom, rect.width.toDouble() * zoom, width.toFloat()).roundToInt()
                    minY = ReadingGeometry.clampAxis(Double.NEGATIVE_INFINITY, rect.top * zoom, rect.height.toDouble() * zoom, height.toFloat()).roundToInt()
                    maxY = ReadingGeometry.clampAxis(Double.POSITIVE_INFINITY, rect.top * zoom, rect.height.toDouble() * zoom, height.toFloat()).roundToInt()
                }
                scroller.fling(x.toInt(), y.toInt(), -velocityX.toInt(), -velocityY.toInt(), minX, maxX, minY, maxY)
                postInvalidateOnAnimation()
            }
            return true
        }
    })

    private fun applyZoom(value: Float, focusX: Float, focusY: Float, previousFocusX: Float = focusX, previousFocusY: Float = focusY) {
        x = ReadingGeometry.zoomOffset(x, focusX, zoom, value, previousFocusX)
        y = ReadingGeometry.zoomOffset(y, focusY, zoom, value, previousFocusY)
        zoom = value
        clamp(); report(false); invalidate()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // GestureDetector calls performClick in onSingleTapConfirmed.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (engine == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                finishPinch()
                draggingHandle = hitHandle(event.x, event.y)
                if (draggingHandle != Handle.NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                // Complete an interrupted page turn before a new tap/drag starts. Otherwise a tap
                // during the snap could be mistaken for a drag back toward the previous page.
                if (mode == ReadingMode.BOOK && zoom <= 1.001f && !scroller.isFinished) {
                    x = bookPage * width.toDouble(); y = 0.0; invalidate()
                }
                resetMotion(); multiTouch = false; flung = false; gesturePage = bookPage
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (draggingHandle == Handle.NONE) {
                    multiTouch = true; if (!pinching) beginPinch(event)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle != Handle.NONE) {
                    val activeSelection = selection
                    if (activeSelection != null) {
                        val offset = 12f * resources.displayMetrics.density
                        val pt = viewToSpecificPage(activeSelection.page, event.x, event.y - offset)
                        if (pt != null) {
                            val startPt = if (draggingHandle == Handle.START) pt else activeSelection.start
                            val endPt = if (draggingHandle == Handle.END) pt else activeSelection.end
                            onDragSelection?.invoke(activeSelection.page, startPt, endPt)
                        }
                    }
                    return true
                }
                if (pinching) movePinch(event)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = event.getPointerId(event.actionIndex)
                if (lifted == pinchFirst || lifted == pinchSecond) beginPinch(event, event.actionIndex)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (draggingHandle != Handle.NONE) {
                    draggingHandle = Handle.NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                finishPinch()
            }
        }
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (mode == ReadingMode.BOOK && zoom <= 1.001f && !flung && width > 0) {
                val displacement = x / width - gesturePage
                val target = if (abs(displacement) > .18f) gesturePage + if (displacement > 0) 1 else -1 else gesturePage
                animateToPage(target)
            }
            report(true)
            if (pendingCropRebuild && scroller.isFinished && zoom <= 1.001f) applyCropUpdate()
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun animateToPage(requested: Int) {
        val g = geometry ?: return
        bookPage = requested.coerceIn(g.rects.indices)
        if (anchor.page != bookPage) anchor = ReadingAnchor(bookPage)
        val target = bookPage * width
        if (ValueAnimator.areAnimatorsEnabled()) {
            scroller.startScroll(x.toInt(), 0, target - x.toInt(), 0, 210)
        } else { x = target.toDouble(); y = 0.0 }
        report(true); postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            x = scroller.currX.toDouble(); y = scroller.currY.toDouble()
            clamp(mode == ReadingMode.BOOK && zoom <= 1.001f)
            report(false); postInvalidateOnAnimation()
            if (scroller.isFinished) {
                report(true)
                if (pendingCropRebuild && !touching && zoom <= 1.001f) applyCropUpdate()
            }
        }
    }

    private fun report(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastProgressAt < 400) return
        lastProgressAt = now
        val g = geometry ?: return
        val position = position()
        val finished = if (mode == ReadingMode.BOOK) bookPage == g.rects.lastIndex
            else position.page == g.rects.lastIndex || y + height >= g.documentHeight * zoom - 2
        onPosition?.invoke(position, g.rects.size, finished)
        contentDescription = "Page ${position.page + 1} of ${g.rects.size}"
    }

    override fun performClick(): Boolean { super.performClick(); onTap?.invoke(); return true }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ScrollView"
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        if (mode == ReadingMode.CONTINUOUS) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
        } else {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
        }
    }
    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id -> { jumpTo(position().page + 1, true); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id -> { jumpTo(position().page - 1, true); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> { jumpTo(position().page + 1, true); true }
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> { jumpTo(position().page - 1, true); true }
        else -> super.onKeyDown(keyCode, event)
    }
    override fun onDetachedFromWindow() {
        report(true); resetMotion()
        engine?.let {
            if (it.onRendered === rendered) it.onRendered = null
            if (it.onCropUpdated === cropUpdated) it.onCropUpdated = null
        }
        super.onDetachedFromWindow()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        engine?.onRendered = rendered
        engine?.onCropUpdated = cropUpdated
    }
}
