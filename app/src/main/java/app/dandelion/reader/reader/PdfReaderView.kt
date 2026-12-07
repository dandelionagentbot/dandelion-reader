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
    private var engine: PdfEngine? = null
    private var geometry: ReadingGeometry? = null
    private var mode = ReadingMode.CONTINUOUS
    private var anchor = ReadingAnchor(0)
    private var bookPage = 0
    private var x = 0.0
    private var y = 0.0
    var zoom = 1f; private set
    val readingMode: ReadingMode get() = mode
    private var lastProgressAt = 0L
    private var multiTouch = false
    private var flung = false
    private var gesturePage = 0
    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val errorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics); textAlign = Paint.Align.CENTER }
    private val destination = RectF()
    private val drawRequests = ArrayList<RenderKey>(48)
    private val seenRequests = HashSet<RenderKey>(64)
    private val rendered: () -> Unit = { postInvalidateOnAnimation() }
    var onTap: (() -> Unit)? = null
    var onPosition: ((ReadingAnchor, Int, Boolean) -> Unit)? = null

    init {
        setBackgroundColor(Color.rgb(9, 11, 12))
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun bind(document: PdfEngine, initial: ReadingAnchor, readingMode: ReadingMode) {
        if (engine === document) return
        engine?.let { if (it.onRendered === rendered) it.onRendered = null }
        engine = document
        document.onRendered = rendered
        anchor = initial.copy(page = initial.page.coerceIn(document.pages.indices), fraction = initial.fraction.coerceIn(0f, 1f))
        mode = readingMode
        bookPage = anchor.page
        contentDescription = "Page ${anchor.page + 1} of ${document.pages.size}"
        rebuild()
    }

    fun setReadingMode(value: ReadingMode) {
        if (mode == value) return
        val current = position()
        anchor = if (mode == ReadingMode.BOOK && current.page == anchor.page) anchor else current
        mode = value
        bookPage = anchor.page
        resetMotion(); rebuild(); report(true)
    }

    fun jumpTo(page: Int, animate: Boolean = false) {
        val g = geometry ?: return
        anchor = ReadingAnchor(page.coerceIn(g.rects.indices))
        if (animate && mode == ReadingMode.BOOK && zoom == 1f) animateToPage(anchor.page)
        else { resetMotion(); bookPage = anchor.page; zoom = 1f; restoreAnchor(); report(true); invalidate() }
    }

    fun position(): ReadingAnchor = geometry?.anchor(x, y, zoom, bookPage) ?: anchor
    fun savePosition() { report(true) }

    private fun resetMotion() { scroller.forceFinished(true); zoomAnimator?.cancel() }
    private fun rebuild() {
        val document = engine ?: return
        if (width <= 0 || height <= 0) return
        geometry = ReadingGeometry(document.pages, width.toFloat(), height.toFloat(), mode, 4 * resources.displayMetrics.density)
        zoom = 1f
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
        for (page in first..last) {
            val rect = g.rects[page]
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val w = rect.width * zoom
            val h = rect.height * zoom
            if (left >= width || left + w <= 0 || top >= height || top + h <= 0) continue
            destination.set(left, top, left + w, top + h)
            canvas.drawRect(destination, pagePaint)
            document.bitmap(RenderKey(page))?.let { canvas.drawBitmap(it, null, destination, paint) }
            if (document.pageFailed(page)) canvas.drawText("Unable to render page ${page + 1}", left + w / 2, top + min(h / 2, height / 2f), errorPaint)
            val source = document.pages[page]
            val actualScale = w / source.width
            val quality = min(1f, sqrt(document.tileBudget / (width.toFloat() * height * 4f * 1.8f)))
            val level = PdfEngine.levelForScale(actualScale * quality)
            val renderScale = PdfEngine.scaleForLevel(level)
            val fullW = ceil(source.width * renderScale).toInt().coerceAtLeast(1)
            val fullH = ceil(source.height * renderScale).toInt().coerceAtLeast(1)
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
        }
        // Nearby low-cost page previews bridge even fast flings; no bitmap per page is retained.
        for (distance in 1..3) {
            if (last + distance < g.rects.size) enqueueRender(RenderKey(last + distance))
            if (first - distance >= 0) enqueueRender(RenderKey(first - distance))
        }
        document.request(drawRequests)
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
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { performClick(); return true }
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
            if (pinching || multiTouch) return true
            if (mode == ReadingMode.CONTINUOUS || zoom > 1.001f) { x += distanceX; y += distanceY; clamp() }
            else if (e1 != null && abs(e2.x - e1.x) > abs(e2.y - e1.y)) { x += distanceX; clamp(paging = true) }
            report(false); postInvalidateOnAnimation(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (multiTouch || pinching) return true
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
                finishPinch()
                // Complete an interrupted page turn before a new tap/drag starts. Otherwise a tap
                // during the snap could be mistaken for a drag back toward the previous page.
                if (mode == ReadingMode.BOOK && zoom <= 1.001f && !scroller.isFinished) {
                    x = bookPage * width.toDouble(); y = 0.0; invalidate()
                }
                resetMotion(); multiTouch = false; flung = false; gesturePage = bookPage
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multiTouch = true; if (!pinching) beginPinch(event) }
            MotionEvent.ACTION_MOVE -> if (pinching) movePinch(event)
            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = event.getPointerId(event.actionIndex)
                if (lifted == pinchFirst || lifted == pinchSecond) beginPinch(event, event.actionIndex)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finishPinch()
        }
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (mode == ReadingMode.BOOK && zoom <= 1.001f && !flung && width > 0) {
                val displacement = x / width - gesturePage
                val target = if (abs(displacement) > .18f) gesturePage + if (displacement > 0) 1 else -1 else gesturePage
                animateToPage(target)
            }
            report(true)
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
            if (scroller.isFinished) report(true)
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
        engine?.let { if (it.onRendered === rendered) it.onRendered = null }
        super.onDetachedFromWindow()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); engine?.onRendered = rendered }
}
