package app.dandelion.reader.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import app.dandelion.reader.data.DrawingCodec
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.DrawingPoint
import app.dandelion.reader.data.HighlightRect
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.PaperReadingLayout
import app.dandelion.reader.data.PdfDrawingEntity
import app.dandelion.reader.data.PdfHighlightCodec
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import app.dandelion.reader.data.ReadingMode
import kotlin.math.*

/** Hue-preserving ColorMatrix filters and matching backdrop/page fill colors per reading theme. */
object PageThemeFilter {
    fun colorMatrix(theme: PageTheme): FloatArray? = when (theme) {
        PageTheme.ORIGINAL -> null
        PageTheme.SEPIA -> floatArrayOf(
            0.96f, 0f, 0f, 0f, 6f,
            0f, 0.91f, 0f, 0f, 3f,
            0f, 0f, 0.80f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        // Hue-preserving lightness inversion (180° RGB hue rotation composed with inversion),
        // mapped to Dandelion's twilight charcoal surface (#14181A) and soft ivory ink (#E4E6DF).
        PageTheme.DARK -> huePreservingInvertMatrix(
            bgR = 20f, bgG = 24f, bgB = 26f,
            fgR = 228f, fgG = 230f, fgB = 223f,
        )
        // Deep OLED-friendly charcoal (#0A0B0C) with warm amber-parchment ink (#D8C8A8).
        PageTheme.NIGHT -> huePreservingInvertMatrix(
            bgR = 10f, bgG = 11f, bgB = 12f,
            fgR = 216f, fgG = 200f, fgB = 168f,
        )
    }

    private fun huePreservingInvertMatrix(
        bgR: Float, bgG: Float, bgB: Float,
        fgR: Float, fgG: Float, fgB: Float,
    ): FloatArray {
        val sr = (fgR - bgR) / 255f
        val sg = (fgG - bgG) / 255f
        val sb = (fgB - bgB) / 255f
        return floatArrayOf(
            sr / 3f, -2f * sr / 3f, -2f * sr / 3f, 0f, fgR,
            -2f * sg / 3f, sg / 3f, -2f * sg / 3f, 0f, fgG,
            -2f * sb / 3f, -2f * sb / 3f, sb / 3f, 0f, fgB,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    fun colorFilter(theme: PageTheme): ColorFilter? = colorMatrix(theme)?.let { ColorMatrixColorFilter(ColorMatrix(it)) }

    fun backdropColor(theme: PageTheme): Int = when (theme) {
        PageTheme.ORIGINAL -> Color.rgb(9, 11, 12)
        PageTheme.SEPIA -> Color.rgb(20, 18, 15)
        PageTheme.DARK -> Color.rgb(9, 11, 12)
        PageTheme.NIGHT -> Color.rgb(5, 6, 7)
    }

    fun pageFillColor(theme: PageTheme): Int = when (theme) {
        PageTheme.ORIGINAL -> Color.WHITE
        PageTheme.SEPIA -> Color.rgb(245, 232, 204)
        PageTheme.DARK -> Color.rgb(20, 24, 26)
        PageTheme.NIGHT -> Color.rgb(10, 11, 12)
    }
}

/** Native gesture surface: continuous document coordinates and fitted, snapping horizontal single/double pages (LTR & RTL). */
class PdfReaderView(context: Context) : View(context) {
    private enum class Handle { NONE, START, END }
    private data class VisiblePageEntry(val page: Int, val part: Int, val rect: PageRect)
    private data class ParsedHighlight(val entity: PdfHighlightEntity, val rects: List<HighlightRect>)
    private data class ParsedDrawing(val entity: PdfDrawingEntity, val points: List<DrawingPoint>)

    private var engine: PdfEngine? = null
    private var geometry: ReadingGeometry? = null
    private var mode = ReadingMode.CONTINUOUS
    private var rtl = false
    private var tapZonesEnabled = true
    private var pageTheme = PageTheme.ORIGINAL
    private var cropMargins = false
    private var anchor = ReadingAnchor(0)
    private var bookSlot = 0
    private var bookPage = 0
    private var x = 0.0
    private var y = 0.0
    var zoom = 1f; private set
    val readingMode: ReadingMode get() = mode
    val isRtl: Boolean get() = rtl
    private var lastProgressAt = 0L
    private var multiTouch = false
    private var touching = false
    private var scrubbing = false
    private var pendingGeometryRebuild = false
    private var flung = false
    private var gestureSlot = 0
    private var draggingHandle = Handle.NONE
    private val tapClassifier = ReaderTapClassifier(
        touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        doubleTapSlopPx = ReaderGestureConfig.DOUBLE_TAP_SLOP_DP * resources.displayMetrics.density,
    )
    private var pendingTapX = 0f
    private var pendingTapY = 0f
    private val pendingSingleTapRunnable = Runnable { handleConfirmedSingleTap(pendingTapX, pendingTapY) }
    private var searchMatches: List<PdfSearchMatch> = emptyList()
    private var searchMatchesByPage: Map<Int, List<Pair<Int, PdfSearchMatch>>> = emptyMap()
    private var activeMatchIndex = -1
    private var highlights: List<PdfHighlightEntity> = emptyList()
    private var highlightsByPage: Map<Int, List<ParsedHighlight>> = emptyMap()
    private var drawings: List<PdfDrawingEntity> = emptyList()
    private var drawingsByPage: Map<Int, List<ParsedDrawing>> = emptyMap()
    private var drawingMode = false
    private var drawingEraser = false
    private var drawingColorArgb = DrawingColors.DEFAULT_COLOR
    private var drawingStrokeWidth = DrawingColors.DEFAULT_STROKE_WIDTH
    private var activeStrokePage = -1
    private val activeStrokePoints = ArrayList<DrawingPoint>(64)
    private val erasedIdsThisGesture = HashSet<String>()
    private var selection: PdfSelection? = null
    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null
    private var zoomTargetZoom: Float? = null
    private var zoomTargetX = 0.0
    private var zoomTargetY = 0.0
    private var readingDirection = 1
    private var lastObservedPage = -1
    private val fastFlingVelocityThresholdPxS = 2200f * resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val exactPaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val snappedDestination = RectF()
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val errorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics); textAlign = Paint.Align.CENTER }
    private var highlightAccentColor: Int = Color.rgb(200, 217, 193)
    private var highlightWarmColor: Int = Color.rgb(215, 199, 158)
    private var highlightOnAccentColor: Int = Color.rgb(13, 16, 17)
    private val matchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activeMatchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val savedHighlightMultiplyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    }
    private val savedHighlightOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightCommentUnderlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }
    private val drawingStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val drawingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val drawingPath = Path()
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val destination = RectF()
    private val previewSrc = Rect()
    private val highlightRect = RectF()
    private val sourceTempRect = RectF()
    private val drawRequests = ArrayList<RenderKey>(64)
    private val seenRequests = HashSet<RenderKey>(96)
    private val visiblePageBuffer = ArrayList<Int>(8)
    private val visibleEntries = ArrayList<VisiblePageEntry>(8)
    private val tileOrderBuffer = ArrayList<Long>(32)
    private val rendered: () -> Unit = { postInvalidateOnAnimation() }
    private val geometryUpdated: () -> Unit = { post { applyGeometryUpdate() } }
    var onTap: (() -> Unit)? = null
    var onPosition: ((ReadingAnchor, Int, Boolean) -> Unit)? = null
    var onPositionSettled: ((ReadingAnchor, Int, Boolean) -> Unit)? = null
    var onVisiblePagesChanged: ((List<Int>) -> Unit)? = null
    var onLongPressPage: ((Int, PointF) -> Unit)? = null
    var onDragSelection: ((Int, PointF, PointF) -> Unit)? = null
    var onSelectionCleared: (() -> Unit)? = null
    var onSelectionBoundsChanged: ((RectF?) -> Unit)? = null
    var onLinkTapped: ((PdfLink) -> Unit)? = null
    var onHighlightTapped: ((PdfHighlightEntity, RectF) -> Unit)? = null
    var onHighlightLongPressed: ((PdfHighlightEntity, RectF) -> Unit)? = null
    var onDrawingStrokeFinished: ((Int, List<DrawingPoint>) -> Unit)? = null
    var onEraseDrawingStroke: ((String) -> Unit)? = null
    private var selectionAnchorPt: PointF? = null
    private var lastReportedSelectionBounds: RectF? = null

    init {
        setBackgroundColor(PageThemeFilter.backdropColor(pageTheme))
        applyHighlightPaints()
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setHighlightPalette(accentColor: Int, warmColor: Int, onAccentColor: Int) {
        if (highlightAccentColor == accentColor && highlightWarmColor == warmColor && highlightOnAccentColor == onAccentColor) return
        highlightAccentColor = accentColor
        highlightWarmColor = warmColor
        highlightOnAccentColor = onAccentColor
        applyHighlightPaints()
        invalidate()
    }

    private fun applyHighlightPaints() {
        val dark = pageTheme == PageTheme.DARK || pageTheme == PageTheme.NIGHT
        matchPaint.color = withAlpha(highlightWarmColor, if (dark) 105 else 85)
        activeMatchPaint.color = withAlpha(highlightAccentColor, if (dark) 150 else 130)
        selectionPaint.color = withAlpha(highlightAccentColor, if (dark) 110 else 95)
        handlePaint.color = highlightAccentColor
        handleStrokePaint.color = highlightOnAccentColor
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    fun bind(
        document: PdfEngine,
        initial: ReadingAnchor,
        readingMode: ReadingMode,
        crop: Boolean = false,
        theme: PageTheme = PageTheme.ORIGINAL,
        isRtl: Boolean = false,
        tapZones: Boolean = true,
    ) {
        tapZonesEnabled = tapZones
        if (engine === document) {
            setCropMargins(crop)
            setPageTheme(theme)
            setReadingMode(readingMode, isRtl)
            return
        }
        engine?.let {
            if (it.onRendered === rendered) it.onRendered = null
            if (it.onCropUpdated === geometryUpdated) it.onCropUpdated = null
            if (it.onGeometryUpdated === geometryUpdated) it.onGeometryUpdated = null
        }
        engine = document
        cropMargins = crop
        document.setCropEnabled(crop)
        document.onRendered = rendered
        document.onCropUpdated = geometryUpdated
        document.onGeometryUpdated = geometryUpdated
        setPageTheme(theme)
        anchor = initial.copy(page = initial.page.coerceIn(document.pages.indices), fraction = initial.fraction.coerceIn(0f, 1f))
        mode = readingMode
        rtl = isRtl
        bookPage = anchor.page
        bookSlot = anchor.page
        contentDescription = app.dandelion.reader.i18n.tr("Page ${anchor.page + 1} of ${document.pages.size}", "Página ${anchor.page + 1} de ${document.pages.size}")
        rebuild()
    }

    internal fun bindGeometryForTest(
        pages: List<PageSize>,
        readingMode: ReadingMode = ReadingMode.BOOK,
        isRtl: Boolean = false,
        tapZones: Boolean = true,
    ) {
        tapZonesEnabled = tapZones
        mode = readingMode
        rtl = isRtl
        anchor = ReadingAnchor(0)
        bookPage = 0
        bookSlot = 0
        zoom = 1f
        geometry = ReadingGeometry(
            pages = pages,
            width = width.toFloat().coerceAtLeast(1f),
            height = height.toFloat().coerceAtLeast(1f),
            mode = mode,
            gap = 4 * resources.displayMetrics.density,
            rtl = rtl,
        )
        restoreAnchor()
    }

    fun setTapZonesEnabled(enabled: Boolean) {
        tapZonesEnabled = enabled
    }

    fun setPageTheme(theme: PageTheme) {
        if (pageTheme == theme) return
        pageTheme = theme
        val filter = PageThemeFilter.colorFilter(theme)
        paint.colorFilter = filter
        exactPaint.colorFilter = filter
        pagePaint.color = PageThemeFilter.pageFillColor(theme)
        setBackgroundColor(PageThemeFilter.backdropColor(theme))
        val dark = theme == PageTheme.DARK || theme == PageTheme.NIGHT
        errorPaint.color = if (dark) Color.rgb(154, 165, 165) else Color.DKGRAY
        applyHighlightPaints()
        invalidate()
    }

    fun setCropMargins(enabled: Boolean) {
        if (cropMargins == enabled) return
        cropMargins = enabled
        val document = engine ?: return
        val current = position()
        anchor = if (mode.isPaged && current.page == anchor.page) anchor else current
        document.setCropEnabled(enabled)
        rebuild(keepZoom = false)
    }

    fun setReadingMode(value: ReadingMode, isRtl: Boolean = false) {
        if (mode == value && rtl == isRtl) return
        val current = position()
        anchor = if (mode.isPaged && current.page == anchor.page && mode != ReadingMode.PAPER) anchor else current
        mode = value
        rtl = isRtl
        bookPage = anchor.page
        resetMotion(); rebuild(); report(true)
    }

    fun setHighlights(items: List<PdfHighlightEntity>) {
        if (highlights == items) return
        highlights = items
        highlightsByPage = if (items.isEmpty()) {
            emptyMap()
        } else {
            val grouped = HashMap<Int, ArrayList<ParsedHighlight>>()
            for (item in items) {
                val decoded = PdfHighlightCodec.decodeRects(item.rectsJson)
                if (decoded.isNotEmpty()) {
                    grouped.getOrPut(item.page) { ArrayList() }.add(ParsedHighlight(item, decoded))
                }
            }
            grouped
        }
        invalidate()
    }

    fun setDrawings(items: List<PdfDrawingEntity>) {
        if (drawings == items) return
        drawings = items
        drawingsByPage = if (items.isEmpty()) {
            emptyMap()
        } else {
            val grouped = HashMap<Int, ArrayList<ParsedDrawing>>()
            for (item in items) {
                val decoded = DrawingCodec.decodePoints(item.pointsJson)
                if (decoded.isNotEmpty()) {
                    grouped.getOrPut(item.page) { ArrayList() }.add(ParsedDrawing(item, decoded))
                }
            }
            grouped
        }
        invalidate()
    }

    fun setDrawingTool(active: Boolean, eraser: Boolean, colorArgb: Int, strokeWidth: Float) {
        val cleanColor = DrawingColors.sanitizeColor(colorArgb)
        val cleanWidth = DrawingColors.sanitizeStrokeWidth(strokeWidth)
        if (drawingMode == active && drawingEraser == eraser && drawingColorArgb == cleanColor && drawingStrokeWidth == cleanWidth) return
        drawingMode = active
        drawingEraser = eraser
        drawingColorArgb = cleanColor
        drawingStrokeWidth = cleanWidth
        if (!active || eraser) {
            activeStrokePage = -1
            activeStrokePoints.clear()
        }
        invalidate()
    }

    fun setSearchResults(matches: List<PdfSearchMatch>, activeIndex: Int) {
        if (searchMatches === matches && activeMatchIndex == activeIndex) return
        searchMatches = matches
        activeMatchIndex = activeIndex
        searchMatchesByPage = if (matches.isEmpty()) {
            emptyMap()
        } else {
            val grouped = HashMap<Int, ArrayList<Pair<Int, PdfSearchMatch>>>()
            for (i in matches.indices) {
                val match = matches[i]
                grouped.getOrPut(match.page) { ArrayList() }.add(i to match)
            }
            grouped
        }
        invalidate()
    }

    fun setSelection(value: PdfSelection?) {
        if (selection == value) return
        selection = value
        if (value == null) {
            draggingHandle = Handle.NONE
            selectionAnchorPt = null
        }
        notifySelectionBounds()
        invalidate()
    }

    private fun activePageLayout(page: Int): Pair<PageRect, Int>? {
        val g = geometry ?: return null
        if (page !in g.rects.indices) return null
        return if (mode == ReadingMode.PAPER) {
            val slot = bookSlot.coerceIn(g.spreads.indices)
            val spread = g.spreads[slot]
            if (spread.primaryPage == page) {
                g.spreadBounds(slot) to spread.part
            } else {
                val targetSlot = g.slotForPage(page, 0)
                g.spreadBounds(targetSlot) to 0
            }
        } else {
            g.rects[page] to -1
        }
    }

    fun selectionBoundsInView(sel: PdfSelection? = selection): RectF? {
        val active = sel ?: return null
        if (engine == null || active.bounds.isEmpty()) return null
        val (rect, part) = activePageLayout(active.page) ?: return null
        val pageLeft = (rect.left * zoom - x).toFloat()
        val pageTop = (rect.top * zoom - y).toFloat()
        val pageW = rect.width * zoom
        val pageH = rect.height * zoom
        val out = RectF()
        val temp = RectF()
        var initialized = false
        for (b in active.bounds) {
            pageRectToView(active.page, part, b, pageLeft, pageTop, pageW, pageH, temp)
            if (!initialized) {
                out.set(temp)
                initialized = true
            } else {
                out.union(temp)
            }
        }
        return if (initialized) out else null
    }

    private fun notifySelectionBounds() {
        val cb = onSelectionBoundsChanged ?: return
        val next = selectionBoundsInView(selection)
        val prev = lastReportedSelectionBounds
        val changed = when {
            next == null && prev == null -> false
            next == null || prev == null -> true
            else -> abs(next.left - prev.left) > 1.5f ||
                abs(next.top - prev.top) > 1.5f ||
                abs(next.right - prev.right) > 1.5f ||
                abs(next.bottom - prev.bottom) > 1.5f
        }
        if (changed) {
            lastReportedSelectionBounds = next?.let(::RectF)
            cb(next?.let(::RectF))
        }
    }

    fun visiblePages(): List<Int> {
        val g = geometry ?: return listOf(anchor.page)
        if (g.rects.isEmpty()) return emptyList()
        return if (mode.isPaged) {
            g.spreads.getOrNull(bookSlot.coerceIn(g.spreads.indices))?.pageIndices ?: listOf(bookPage)
        } else {
            listOf(position().page)
        }
    }

    fun stepForward() = step(forward = true)
    fun stepBackward() = step(forward = false)

    private fun step(forward: Boolean) {
        readingDirection = if (forward) 1 else -1
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        if (mode == ReadingMode.CONTINUOUS) {
            val stepPx = (height * 0.72f).roundToInt().coerceAtLeast(1)
            val maxY = (g.documentHeight * zoom - height).coerceAtLeast(0.0)
            val targetY = (y + if (forward) stepPx else -stepPx).coerceIn(0.0, maxY)
            val dy = (targetY - y).roundToInt()
            if (dy == 0) return
            resetMotion()
            if (ValueAnimator.areAnimatorsEnabled()) {
                scroller.startScroll(x.toInt(), y.toInt(), 0, dy, 210)
                postInvalidateOnAnimation()
            } else {
                y = targetY
                clamp()
                report(true)
                invalidate()
            }
        } else {
            val nextSlot = (bookSlot + if (forward) 1 else -1).coerceIn(g.spreads.indices)
            if (nextSlot == bookSlot) return
            if (zoom > 1.001f) {
                resetMotion()
                zoom = 1f
                bookSlot = nextSlot
                val spread = g.spreads[bookSlot]
                bookPage = spread.primaryPage
                anchor = ReadingAnchor(bookPage, if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(spread.part.coerceAtLeast(0)) else 0f)
                x = g.visualSlotFor(bookSlot) * width.toDouble()
                y = 0.0
                report(true)
                invalidate()
            } else {
                animateToSlot(nextSlot)
            }
        }
    }

    fun jumpTo(page: Int, fraction: Float = 0f, animate: Boolean = false) {
        scrubbing = false
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        val clamped = page.coerceIn(g.rects.indices)
        anchor = ReadingAnchor(clamped, fraction.coerceIn(0f, 1f))
        val targetSlot = g.slotForAnchor(anchor)
        if (animate && mode.isPaged && zoom <= 1.001f) {
            animateToSlot(targetSlot)
        } else {
            resetMotion()
            bookSlot = targetSlot
            bookPage = if (mode.isPaged) g.spreads[bookSlot].primaryPage else clamped
            zoom = 1f
            restoreAnchor()
            report(true)
            if (pendingGeometryRebuild && scroller.isFinished && zoom <= 1.001f && zoomAnimator == null) {
                applyGeometryUpdate()
            }
            invalidate()
        }
    }

    /**
     * Live-scrubs the PDF surface to [page] (or quadrant [part] in Paper mode) while dragging the bottom slider.
     */
    fun scrubTo(page: Int, part: Int = 0) {
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        val clamped = page.coerceIn(g.rects.indices)
        val safePart = part.coerceIn(0, PaperReadingLayout.PARTS_PER_PAGE - 1)
        scrubbing = true
        resetMotion()
        anchor = ReadingAnchor(clamped, if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(safePart) else 0f)
        bookSlot = g.slotForAnchor(anchor)
        bookPage = if (mode.isPaged) g.spreads[bookSlot].primaryPage else clamped
        zoom = 1f
        restoreAnchor()
        contentDescription = app.dandelion.reader.i18n.tr("Page ${clamped + 1} of ${g.rects.size}", "Página ${clamped + 1} de ${g.rects.size}")
        onVisiblePagesChanged?.invoke(visiblePages())
        invalidate()
    }

    fun finishScrub(page: Int, part: Int = 0) {
        val frac = if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(part) else 0f
        jumpTo(page, fraction = frac, animate = false)
    }

    fun jumpToMatch(match: PdfSearchMatch) {
        val document = engine ?: return
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        val page = match.page.coerceIn(g.rects.indices)
        val fraction = when {
            mode == ReadingMode.PAPER && match.bounds.isNotEmpty() -> {
                val baseCrop = document.cropFor(page)
                val source = document.pages[page]
                val first = match.bounds.first()
                val nx = (first.centerX() / source.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val ny = (first.centerY() / source.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val part = PaperReadingLayout.bestPartForNormalizedPoint(nx, ny, baseCrop.left, baseCrop.top, baseCrop.right, baseCrop.bottom)
                PaperReadingLayout.fractionForPart(part)
            }
            mode == ReadingMode.CONTINUOUS && match.bounds.isNotEmpty() -> {
                val crop = document.cropFor(page)
                val source = document.pages[page]
                val targetY = match.bounds.first().centerY()
                val normalizedInCrop = ((targetY - source.height * crop.top) / (source.height * crop.heightFraction)).coerceIn(0f, 1f)
                val rect = g.rects[page]
                val lead = if (rect.height > 0f) (height * 0.25f) / rect.height else 0f
                (normalizedInCrop - lead).coerceIn(0f, 1f)
            }
            else -> 0f
        }
        anchor = ReadingAnchor(page, fraction)
        resetMotion()
        bookSlot = g.slotForAnchor(anchor)
        bookPage = if (mode.isPaged) g.spreads[bookSlot].primaryPage else page
        zoom = 1f
        restoreAnchor()
        report(true)
        invalidate()
    }

    fun jumpToHighlight(highlight: PdfHighlightEntity) {
        val document = engine ?: return
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        val page = highlight.page.coerceIn(g.rects.indices)
        val firstRect = PdfHighlightCodec.decodeRects(highlight.rectsJson).firstOrNull()
        val fraction = when {
            mode == ReadingMode.PAPER && firstRect != null -> {
                val baseCrop = document.cropFor(page)
                val nx = ((firstRect.left + firstRect.right) * 0.5f).coerceIn(0f, 1f)
                val ny = ((firstRect.top + firstRect.bottom) * 0.5f).coerceIn(0f, 1f)
                val part = PaperReadingLayout.bestPartForNormalizedPoint(nx, ny, baseCrop.left, baseCrop.top, baseCrop.right, baseCrop.bottom)
                PaperReadingLayout.fractionForPart(part)
            }
            mode == ReadingMode.CONTINUOUS && firstRect != null -> {
                val crop = document.cropFor(page)
                val ny = ((firstRect.top + firstRect.bottom) * 0.5f).coerceIn(0f, 1f)
                val normalizedInCrop = ((ny - crop.top) / crop.heightFraction).coerceIn(0f, 1f)
                val rect = g.rects[page]
                val lead = if (rect.height > 0f) (height * 0.25f) / rect.height else 0f
                (normalizedInCrop - lead).coerceIn(0f, 1f)
            }
            else -> 0f
        }
        jumpTo(page, fraction = fraction, animate = false)
    }

    fun position(): ReadingAnchor = geometry?.anchor(x, y, zoom, bookPage, bookSlot) ?: anchor
    fun savePosition() { report(true) }

    private fun resetMotion() {
        scroller.forceFinished(true)
        zoomAnimator?.cancel()
        zoomAnimator = null
        zoomTargetZoom = null
        cancelPendingSingleTap()
    }

    private fun cancelPendingSingleTap() {
        removeCallbacks(pendingSingleTapRunnable)
    }

    private fun applyGeometryUpdate() {
        if (engine == null) return
        if (touching || pinching || scrubbing || !scroller.isFinished || zoom > 1.001f) {
            pendingGeometryRebuild = true
            return
        }
        pendingGeometryRebuild = false
        val current = position()
        anchor = if (mode.isPaged && mode != ReadingMode.PAPER) ReadingAnchor(bookPage) else current
        rebuild(keepZoom = false)
    }

    private fun rebuild(keepZoom: Boolean = false) {
        val document = engine ?: return
        if (width <= 0 || height <= 0) return
        val effective = document.effectivePages()
        geometry = ReadingGeometry(
            pages = effective,
            width = width.toFloat(),
            height = height.toFloat(),
            mode = mode,
            gap = 4 * resources.displayMetrics.density,
            rtl = rtl,
        )
        if (!keepZoom) zoom = 1f
        restoreAnchor()
        onVisiblePagesChanged?.invoke(visiblePages())
        invalidate()
    }

    private fun restoreAnchor() {
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        if (mode == ReadingMode.CONTINUOUS) {
            x = 0.0
            y = g.scrollFor(anchor)
        } else {
            bookSlot = g.slotForAnchor(anchor)
            bookPage = g.spreads[bookSlot].primaryPage
            x = g.visualSlotFor(bookSlot) * width.toDouble()
            y = 0.0
        }
        clamp()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw > 0 && oldh > 0 && geometry != null) anchor = position()
        resetMotion(); rebuild()
    }

    private fun clamp(paging: Boolean = false) {
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        if (mode == ReadingMode.CONTINUOUS) {
            x = x.coerceIn(0.0, (width * (zoom - 1)).toDouble().coerceAtLeast(0.0))
            y = y.coerceIn(0.0, (g.documentHeight * zoom - height).coerceAtLeast(0.0))
        } else if (paging && zoom <= 1.001f) {
            x = x.coerceIn(0.0, g.spreads.lastIndex * width.toDouble()); y = 0.0
        } else {
            val bounds = g.spreadBounds(bookSlot)
            x = ReadingGeometry.clampAxis(x, bounds.left * zoom, bounds.width.toDouble() * zoom, width.toFloat())
            y = ReadingGeometry.clampAxis(y, bounds.top * zoom, bounds.height.toDouble() * zoom, height.toFloat())
        }
    }

    private fun enqueueRender(key: RenderKey) {
        if (seenRequests.add(key)) drawRequests += key
    }

    private fun pageRectToView(page: Int, part: Int, sourceRect: RectF, pageLeft: Float, pageTop: Float, pageW: Float, pageH: Float, out: RectF) {
        val document = engine ?: return
        val source = document.pages[page]
        val crop = document.cropFor(page, part)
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
        val (rect, part) = activePageLayout(page) ?: return null
        val left = (rect.left * zoom - x).toFloat()
        val top = (rect.top * zoom - y).toFloat()
        val w = rect.width * zoom
        val h = rect.height * zoom
        val source = document.pages[page]
        val crop = document.cropFor(page, part)
        val vx = left + ((pt.x - source.width * crop.left) / (source.width * crop.widthFraction)) * w
        val vy = top + ((pt.y - source.height * crop.top) / (source.height * crop.heightFraction)) * h
        return PointF(vx, vy)
    }

    private fun viewToPage(vx: Float, vy: Float): Pair<Int, PointF>? {
        val document = engine ?: return null
        val g = geometry ?: return null
        if (g.rects.isEmpty()) return null
        val candidates: List<VisiblePageEntry> = if (mode == ReadingMode.CONTINUOUS) {
            (g.pageAt(y / zoom)..g.pageAt((y + height) / zoom)).map { p -> VisiblePageEntry(p, -1, g.rects[p]) }
        } else if (mode == ReadingMode.PAPER) {
            val slot = bookSlot.coerceIn(g.spreads.indices)
            val spread = g.spreads[slot]
            listOf(VisiblePageEntry(spread.primaryPage, spread.part, g.spreadBounds(slot)))
        } else {
            g.spreads[bookSlot.coerceIn(g.spreads.indices)].pageIndices.map { p -> VisiblePageEntry(p, -1, g.rects[p]) }
        }
        for (entry in candidates) {
            val rect = entry.rect
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val w = rect.width * zoom
            val h = rect.height * zoom
            if (vx >= left && vx <= left + w && vy >= top && vy <= top + h) {
                val source = document.pages[entry.page]
                val crop = document.cropFor(entry.page, entry.part)
                val px = (source.width * (crop.left + ((vx - left) / w) * crop.widthFraction)).coerceIn(0f, source.width)
                val py = (source.height * (crop.top + ((vy - top) / h) * crop.heightFraction)).coerceIn(0f, source.height)
                return entry.page to PointF(px, py)
            }
        }
        return null
    }

    private fun viewToSpecificPage(page: Int, vx: Float, vy: Float): PointF? {
        val document = engine ?: return null
        val (rect, part) = activePageLayout(page) ?: return null
        val left = (rect.left * zoom - x).toFloat()
        val top = (rect.top * zoom - y).toFloat()
        val w = rect.width * zoom
        val h = rect.height * zoom
        val source = document.pages[page]
        val crop = document.cropFor(page, part)
        val px = (source.width * (crop.left + ((vx - left) / w) * crop.widthFraction)).coerceIn(0f, source.width)
        val py = (source.height * (crop.top + ((vy - top) / h) * crop.heightFraction)).coerceIn(0f, source.height)
        return PointF(px, py)
    }

    private fun enqueueSharpNeighbor(document: PdfEngine, rect: PageRect, page: Int, part: Int = -1) {
        if (page !in document.pages.indices) return
        if (cropMargins && !document.hasCrop(page)) {
            enqueueRender(RenderKey(page))
        }
        val crop = document.cropFor(page, part)
        val source = document.pages[page]
        val croppedW = (source.width * crop.widthFraction).coerceAtLeast(1f)
        val croppedH = (source.height * crop.heightFraction).coerceAtLeast(1f)
        val exactW = rect.width.roundToInt().coerceIn(64, PdfEngine.MAX_SINGLE_PASS_WIDTH)
        val exactH = (croppedH * (exactW / croppedW)).roundToInt().coerceAtLeast(1)
        val level = PdfEngine.levelForScale(exactW / croppedW)
        if (document.canUseFullPage(exactW, exactH)) {
            val cached = document.bestFullPageEntry(page, part)
            if (cached != null && cached.first.exactWidth > 0 && abs(cached.first.exactWidth - exactW) <= 2) return
            enqueueRender(RenderKey(page, level, PdfEngine.FULL_PAGE_TILE, PdfEngine.FULL_PAGE_TILE, exactWidth = exactW, part = part))
        } else {
            enqueueRender(RenderKey(page))
        }
    }

    private fun enqueueCenterOutTiles(
        page: Int,
        part: Int,
        level: Int,
        startX: Int,
        endX: Int,
        startY: Int,
        endY: Int,
        maxTx: Int,
        maxTy: Int,
        centerTileX: Float,
        centerTileY: Float,
        maxPanAheadTiles: Int,
    ) {
        if (startX > endX || startY > endY) return
        tileOrderBuffer.clear()
        for (ty in startY..endY) {
            val dy = (ty + 0.5f) - centerTileY
            for (tx in startX..endX) {
                val dx = (tx + 0.5f) - centerTileX
                val distSq = ((dx * dx + dy * dy) * 1024f).toLong().coerceAtMost(0x7FFF_FFFFL)
                tileOrderBuffer.add((distSq shl 32) or ((ty.toLong() and 0xFFFFL) shl 16) or (tx.toLong() and 0xFFFFL))
            }
        }
        tileOrderBuffer.sort()
        for (i in tileOrderBuffer.indices) {
            val packed = tileOrderBuffer[i]
            val tx = (packed and 0xFFFFL).toInt()
            val ty = ((packed ushr 16) and 0xFFFFL).toInt()
            enqueueRender(RenderKey(page, level, tx, ty, part = part))
        }
        if (maxPanAheadTiles > 0) {
            val ringStartX = (startX - 1).coerceAtLeast(0)
            val ringEndX = (endX + 1).coerceAtMost(maxTx)
            val ringStartY = (startY - 1).coerceAtLeast(0)
            val ringEndY = (endY + 1).coerceAtMost(maxTy)
            tileOrderBuffer.clear()
            for (ty in ringStartY..ringEndY) {
                val dy = (ty + 0.5f) - centerTileY
                for (tx in ringStartX..ringEndX) {
                    if (tx in startX..endX && ty in startY..endY) continue
                    val dx = (tx + 0.5f) - centerTileX
                    val distSq = ((dx * dx + dy * dy) * 1024f).toLong().coerceAtMost(0x7FFF_FFFFL)
                    tileOrderBuffer.add((distSq shl 32) or ((ty.toLong() and 0xFFFFL) shl 16) or (tx.toLong() and 0xFFFFL))
                }
            }
            tileOrderBuffer.sort()
            val limit = min(maxPanAheadTiles, tileOrderBuffer.size)
            for (i in 0 until limit) {
                val packed = tileOrderBuffer[i]
                val tx = (packed and 0xFFFFL).toInt()
                val ty = ((packed ushr 16) and 0xFFFFL).toInt()
                enqueueRender(RenderKey(page, level, tx, ty, part = part))
            }
        }
    }

    private fun enqueuePredictiveZoomTarget(document: PdfEngine, quality: Float) {
        val targetZoom = zoomTargetZoom ?: return
        val targetX = zoomTargetX
        val targetY = zoomTargetY
        for (idx in visibleEntries.indices) {
            val entry = visibleEntries[idx]
            val page = entry.page
            val part = entry.part
            val rect = entry.rect
            val left = (rect.left * targetZoom - targetX).toFloat()
            val top = (rect.top * targetZoom - targetY).toFloat()
            val w = rect.width * targetZoom
            val h = rect.height * targetZoom
            if (left >= width || left + w <= 0 || top >= height || top + h <= 0) continue
            val crop = document.cropFor(page, part)
            val source = document.pages[page]
            val croppedW = (source.width * crop.widthFraction).coerceAtLeast(1f)
            val croppedH = (source.height * crop.heightFraction).coerceAtLeast(1f)
            val actualScale = w / croppedW
            val level = PdfEngine.levelForScale(actualScale * quality)
            val renderScale = PdfEngine.scaleForLevel(level)
            val fullW = ceil(croppedW * renderScale).toInt().coerceAtLeast(1)
            val fullH = ceil(croppedH * renderScale).toInt().coerceAtLeast(1)
            if (targetZoom <= 1.15f && document.canUseFullPage(fullW, fullH)) {
                val cached = document.bestFullPageEntry(page, part)
                if (cached == null || !PdfEngine.isAcceptableFullPageLevel(cached.first.level, level)) {
                    enqueueRender(RenderKey(page, level, PdfEngine.FULL_PAGE_TILE, PdfEngine.FULL_PAGE_TILE, part = part))
                }
            } else {
                val tileDisplaySize = PdfEngine.TILE * actualScale / renderScale
                val maxTx = (fullW - 1) / PdfEngine.TILE
                val maxTy = (fullH - 1) / PdfEngine.TILE
                val startX = floor(max(0f, -left) / tileDisplaySize).toInt().coerceIn(0, maxTx)
                val endX = floor((min(w, width - left) - .01f) / tileDisplaySize).toInt().coerceIn(startX, maxTx)
                val startY = floor(max(0f, -top) / tileDisplaySize).toInt().coerceIn(0, maxTy)
                val endY = floor((min(h, height - top) - .01f) / tileDisplaySize).toInt().coerceIn(startY, maxTy)
                val centerTileX = ((width * 0.5f) - left) / tileDisplaySize
                val centerTileY = ((height * 0.5f) - top) / tileDisplaySize
                enqueueCenterOutTiles(
                    page = page,
                    part = part,
                    level = level,
                    startX = startX,
                    endX = endX,
                    startY = startY,
                    endY = endY,
                    maxTx = maxTx,
                    maxTy = maxTy,
                    centerTileX = centerTileX,
                    centerTileY = centerTileY,
                    maxPanAheadTiles = 0,
                )
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val document = engine ?: return
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        visiblePageBuffer.clear()
        visibleEntries.clear()
        if (mode == ReadingMode.CONTINUOUS) {
            val first = g.pageAt(y / zoom)
            val last = g.pageAt((y + height) / zoom)
            for (p in first..last) {
                visiblePageBuffer += p
                visibleEntries += VisiblePageEntry(p, -1, g.rects[p])
            }
        } else if (zoom > 1.001f) {
            val slot = bookSlot.coerceIn(g.spreads.indices)
            val spread = g.spreads[slot]
            if (mode == ReadingMode.PAPER) {
                visiblePageBuffer += spread.primaryPage
                visibleEntries += VisiblePageEntry(spread.primaryPage, spread.part, g.spreadBounds(slot))
            } else {
                for (p in spread.pageIndices) {
                    visiblePageBuffer += p
                    visibleEntries += VisiblePageEntry(p, -1, g.rects[p])
                }
            }
        } else if (width > 0) {
            val firstVisual = floor(x / width).toInt().coerceIn(g.spreads.indices)
            val lastVisual = ceil((x + width) / width - 1e-4).toInt().coerceIn(firstVisual, g.spreads.lastIndex)
            for (vis in firstVisual..lastVisual) {
                val slot = g.slotForVisual(vis)
                val spread = g.spreads[slot]
                if (mode == ReadingMode.PAPER) {
                    visiblePageBuffer += spread.primaryPage
                    visibleEntries += VisiblePageEntry(spread.primaryPage, spread.part, g.spreadBounds(slot))
                } else {
                    for (p in spread.pageIndices) {
                        visiblePageBuffer += p
                        visibleEntries += VisiblePageEntry(p, -1, g.rects[p])
                    }
                }
            }
        }
        if (visibleEntries.isNotEmpty()) {
            val leadKey = if (mode == ReadingMode.PAPER) {
                visibleEntries.first().page * 4 + visibleEntries.first().part.coerceAtLeast(0)
            } else {
                visibleEntries.first().page
            }
            if (lastObservedPage >= 0 && leadKey != lastObservedPage) {
                readingDirection = if (leadKey > lastObservedPage) 1 else -1
            }
            lastObservedPage = leadKey
        }
        drawRequests.clear()
        seenRequests.clear()
        val qualityBudget = max(document.fullPageBudget, document.tileBudget)
        val quality = min(1f, sqrt(qualityBudget / (width.toFloat().coerceAtLeast(1f) * height.toFloat().coerceAtLeast(1f) * 4f * 1.8f)))
        val isFastFlinging = mode == ReadingMode.CONTINUOUS &&
            zoom <= 1.001f &&
            !scroller.isFinished &&
            scroller.currVelocity > fastFlingVelocityThresholdPxS
        val fastMotion = scrubbing || isFastFlinging
        val isAnimatingZoom = zoomAnimator != null && zoomTargetZoom != null
        val suppressTransientZoomRenders = pinching || isAnimatingZoom
        val isSettled = !fastMotion && !suppressTransientZoomRenders && !touching && scroller.isFinished

        // During scrubbing/fast-flinging or undetected margin crops, prioritize fast previews first
        // (skipping pages that already have a cached sharp full-page bitmap during fast motion).
        for (i in visibleEntries.indices) {
            val entry = visibleEntries[i]
            val p = entry.page
            val needsCropPreview = cropMargins && !document.hasCrop(p)
            if (needsCropPreview || (fastMotion && document.bestFullPageBitmap(p, entry.part) == null)) {
                enqueueRender(RenderKey(p))
            }
        }

        val cornerRadius = 2f * resources.displayMetrics.density
        val useMultiplyHighlights = pageTheme == PageTheme.ORIGINAL || pageTheme == PageTheme.SEPIA
        for (idx in visibleEntries.indices) {
            val entry = visibleEntries[idx]
            val page = entry.page
            val part = entry.part
            val rect = entry.rect
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val w = rect.width * zoom
            val h = rect.height * zoom
            if (left >= width || left + w <= 0 || top >= height || top + h <= 0) continue
            destination.set(left, top, left + w, top + h)
            canvas.drawRect(destination, pagePaint)
            val crop = document.cropFor(page, part)
            val source = document.pages[page]
            val croppedSourceW = (source.width * crop.widthFraction).coerceAtLeast(1f)
            val croppedSourceH = (source.height * crop.heightFraction).coerceAtLeast(1f)
            val actualScale = w / croppedSourceW
            val exactW = w.roundToInt().coerceIn(64, PdfEngine.MAX_SINGLE_PASS_WIDTH)
            val exactH = (croppedSourceH * (exactW / croppedSourceW)).roundToInt().coerceAtLeast(1)
            val level = PdfEngine.levelForScale(actualScale * if (zoom <= 1.15f) 1f else quality)
            val renderScale = PdfEngine.scaleForLevel(level)
            val fullW = ceil(croppedSourceW * renderScale).toInt().coerceAtLeast(1)
            val fullH = ceil(croppedSourceH * renderScale).toInt().coerceAtLeast(1)
            // Keep exact 1:1 physical-pixel full-page renders for unzoomed/lightly zoomed reading so
            // PDFium's FreeType-hinted glyphs map directly onto device pixels with zero bilinear blur.
            val useFullPage = zoom <= 1.15f && document.canUseFullPage(exactW, exactH)
            val fullPageKey = if (useFullPage) RenderKey(page, level, PdfEngine.FULL_PAGE_TILE, PdfEngine.FULL_PAGE_TILE, exactWidth = exactW, part = part) else null
            val exactFullPage = fullPageKey?.let { document.bitmap(it) }

            fun drawFullPageCrisp(bmp: Bitmap) {
                val pixelExact = abs(bmp.width - w) <= 1.5f && abs(bmp.height - h) <= 1.5f
                if (pixelExact) {
                    val sl = left.roundToInt().toFloat()
                    val st = top.roundToInt().toFloat()
                    snappedDestination.set(sl, st, sl + bmp.width, st + bmp.height)
                    canvas.drawBitmap(bmp, null, snappedDestination, exactPaint)
                } else {
                    canvas.drawBitmap(bmp, null, destination, paint)
                }
            }

            if (exactFullPage != null) {
                drawFullPageCrisp(exactFullPage)
            } else {
                // Draw best cached sharp full-page bitmap (or preview) so zooming and page turns stay crisp.
                val cachedEntry = document.bestFullPageEntry(page, part)
                if (cachedEntry != null) {
                    drawFullPageCrisp(cachedEntry.second)
                } else {
                    document.bitmap(RenderKey(page))?.let { preview ->
                        previewSrc.set(
                            floor(preview.width * crop.left).toInt().coerceIn(0, preview.width - 1),
                            floor(preview.height * crop.top).toInt().coerceIn(0, preview.height - 1),
                            ceil(preview.width * crop.right).toInt().coerceIn(1, preview.width),
                            ceil(preview.height * crop.bottom).toInt().coerceIn(1, preview.height),
                        )
                        canvas.drawBitmap(preview, previewSrc, destination, paint)
                    }
                }
                if (fullPageKey != null) {
                    val waitingForCrop = cropMargins && !document.hasCrop(page)
                    val alreadyAcceptable = cachedEntry != null &&
                        cachedEntry.first.exactWidth > 0 &&
                        abs(cachedEntry.first.exactWidth - exactW) <= 2
                    if (!fastMotion && !suppressTransientZoomRenders && !alreadyAcceptable && !waitingForCrop) {
                        enqueueRender(fullPageKey)
                    }
                } else {
                    if (!fastMotion && !suppressTransientZoomRenders && cachedEntry == null) {
                        enqueueRender(RenderKey(page))
                    }
                    val tileDisplaySize = PdfEngine.TILE * actualScale / renderScale
                    val maxTx = (fullW - 1) / PdfEngine.TILE
                    val maxTy = (fullH - 1) / PdfEngine.TILE
                    val startX = floor(max(0f, -left) / tileDisplaySize).toInt().coerceIn(0, maxTx)
                    val endX = floor((min(w, width - left) - .01f) / tileDisplaySize).toInt().coerceIn(startX, maxTx)
                    val startY = floor(max(0f, -top) / tileDisplaySize).toInt().coerceIn(0, maxTy)
                    val endY = floor((min(h, height - top) - .01f) / tileDisplaySize).toInt().coerceIn(startY, maxTy)

                    var allExactTilesReady = true
                    for (ty in startY..endY) {
                        for (tx in startX..endX) {
                            if (document.bitmap(RenderKey(page, level, tx, ty, part = part)) == null) {
                                allExactTilesReady = false
                                break
                            }
                        }
                        if (!allExactTilesReady) break
                    }

                    // Keep previous zoom levels' cached tiles visible until every visible tile at the
                    // target level finishes, eliminating blurry flashes when tile 1 of a new level lands.
                    if (!allExactTilesReady) {
                        val recentLevels = document.recentTileLevelsFor(page, part)
                        for (li in recentLevels.indices) {
                            val prevLevel = recentLevels[li]
                            if (prevLevel == level) continue
                            val prevScale = PdfEngine.scaleForLevel(prevLevel)
                            val prevFullW = ceil(croppedSourceW * prevScale).toInt().coerceAtLeast(1)
                            val prevFullH = ceil(croppedSourceH * prevScale).toInt().coerceAtLeast(1)
                            val prevTileDisplay = PdfEngine.TILE * actualScale / prevScale
                            val pMaxTx = (prevFullW - 1) / PdfEngine.TILE
                            val pMaxTy = (prevFullH - 1) / PdfEngine.TILE
                            val pStartX = floor(max(0f, -left) / prevTileDisplay).toInt().coerceIn(0, pMaxTx)
                            val pEndX = floor((min(w, width - left) - .01f) / prevTileDisplay).toInt().coerceIn(pStartX, pMaxTx)
                            val pStartY = floor(max(0f, -top) / prevTileDisplay).toInt().coerceIn(0, pMaxTy)
                            val pEndY = floor((min(h, height - top) - .01f) / prevTileDisplay).toInt().coerceIn(pStartY, pMaxTy)
                            for (ty in pStartY..pEndY) for (tx in pStartX..pEndX) {
                                document.bitmap(RenderKey(page, prevLevel, tx, ty, part = part))?.let { bitmap ->
                                    val tileLeft = left + tx * prevTileDisplay
                                    val tileTop = top + ty * prevTileDisplay
                                    destination.set(tileLeft, tileTop, tileLeft + bitmap.width * actualScale / prevScale, tileTop + bitmap.height * actualScale / prevScale)
                                    canvas.drawBitmap(bitmap, null, destination, paint)
                                }
                            }
                        }
                    }

                    if (!fastMotion && !suppressTransientZoomRenders) {
                        val visibleTileCount = (endX - startX + 1) * (endY - startY + 1)
                        val maxTilesInBudget = document.tileBudget / (PdfEngine.TILE * PdfEngine.TILE * 4)
                        // Strictly cap pan-ahead tiles below remaining tileBudget so prefetched edge
                        // tiles can never evict currently visible tiles and cause res oscillation.
                        val allowedPanAhead = if (isSettled && zoom > 1.001f && visibleEntries.size == 1) {
                            (maxTilesInBudget - 2 - visibleTileCount).coerceIn(0, 4)
                        } else 0
                        val centerTileX = ((width * 0.5f) - left) / tileDisplaySize
                        val centerTileY = ((height * 0.5f) - top) / tileDisplaySize
                        enqueueCenterOutTiles(
                            page = page,
                            part = part,
                            level = level,
                            startX = startX,
                            endX = endX,
                            startY = startY,
                            endY = endY,
                            maxTx = maxTx,
                            maxTy = maxTy,
                            centerTileX = centerTileX,
                            centerTileY = centerTileY,
                            maxPanAheadTiles = allowedPanAhead,
                        )
                    }
                    for (ty in startY..endY) for (tx in startX..endX) {
                        document.bitmap(RenderKey(page, level, tx, ty, part = part))?.let { bitmap ->
                            val tileLeft = left + tx * tileDisplaySize
                            val tileTop = top + ty * tileDisplaySize
                            destination.set(tileLeft, tileTop, tileLeft + bitmap.width * actualScale / renderScale, tileTop + bitmap.height * actualScale / renderScale)
                            canvas.drawBitmap(bitmap, null, destination, paint)
                        }
                    }
                }
            }
            if (document.pageFailed(page)) canvas.drawText(
                app.dandelion.reader.i18n.tr("Unable to render page ${page + 1}", "No se ha podido renderizar la página ${page + 1}"),
                left + w / 2,
                top + min(h / 2, height / 2f),
                errorPaint,
            )

            val savedClip = canvas.save()
            canvas.clipRect(left, top, left + w, top + h)

            // Draw saved persistent user highlights for this page.
            val pageHighlights = highlightsByPage[page]
            if (pageHighlights != null) {
                for (hi in pageHighlights.indices) {
                    val parsed = pageHighlights[hi]
                    val hlPaint = if (useMultiplyHighlights) {
                        savedHighlightMultiplyPaint.color = PdfHighlightColors.multiplyTintArgb(parsed.entity.colorArgb, 0.44f)
                        savedHighlightMultiplyPaint
                    } else {
                        savedHighlightOverlayPaint.color = PdfHighlightColors.translucentArgb(parsed.entity.colorArgb, 0.36f)
                        savedHighlightOverlayPaint
                    }
                    val hasComment = parsed.entity.comment.isNotBlank()
                    if (hasComment) {
                        val baseColor = PdfHighlightColors.sanitizeColor(parsed.entity.colorArgb)
                        highlightCommentUnderlinePaint.color = if (useMultiplyHighlights) {
                            PdfHighlightColors.multiplyTintArgb(baseColor, 0.88f)
                        } else {
                            PdfHighlightColors.translucentArgb(baseColor, 0.85f)
                        }
                    }
                    val underlineInset = 1.5f * resources.displayMetrics.density
                    for (nr in parsed.rects) {
                        sourceTempRect.set(
                            nr.left * source.width,
                            nr.top * source.height,
                            nr.right * source.width,
                            nr.bottom * source.height,
                        )
                        pageRectToView(page, part, sourceTempRect, left, top, w, h, highlightRect)
                        if (highlightRect.right > left && highlightRect.left < left + w &&
                            highlightRect.bottom > top && highlightRect.top < top + h
                        ) {
                            canvas.drawRoundRect(highlightRect, cornerRadius, cornerRadius, hlPaint)
                            if (hasComment && highlightRect.right - highlightRect.left > underlineInset * 2f) {
                                canvas.drawLine(
                                    highlightRect.left + underlineInset,
                                    highlightRect.bottom,
                                    highlightRect.right - underlineInset,
                                    highlightRect.bottom,
                                    highlightCommentUnderlinePaint,
                                )
                            }
                        }
                    }
                }
            }

            // Draw saved persistent user drawings + live active stroke for this page.
            val darkPage = pageTheme == PageTheme.DARK || pageTheme == PageTheme.NIGHT
            val fullUncroppedW = (w / crop.widthFraction).coerceAtLeast(1f)
            val pageDrawings = drawingsByPage[page]
            if (pageDrawings != null) {
                for (di in pageDrawings.indices) {
                    val parsed = pageDrawings[di]
                    drawNormalizedStroke(
                        canvas = canvas,
                        points = parsed.points,
                        crop = crop,
                        pageLeft = left,
                        pageTop = top,
                        pageW = w,
                        pageH = h,
                        strokeWidthPx = (DrawingColors.sanitizeStrokeWidth(parsed.entity.strokeWidth) * fullUncroppedW).coerceAtLeast(1.5f),
                        colorArgb = DrawingColors.displayColorForTheme(parsed.entity.colorArgb, darkPage),
                    )
                }
            }
            if (activeStrokePage == page && activeStrokePoints.isNotEmpty()) {
                drawNormalizedStroke(
                    canvas = canvas,
                    points = activeStrokePoints,
                    crop = crop,
                    pageLeft = left,
                    pageTop = top,
                    pageW = w,
                    pageH = h,
                    strokeWidthPx = (drawingStrokeWidth * fullUncroppedW).coerceAtLeast(1.5f),
                    colorArgb = DrawingColors.displayColorForTheme(drawingColorArgb, darkPage),
                )
            }

            // Draw search highlights for this page via O(1) per-page lookup.
            val pageMatches = searchMatchesByPage[page]
            if (pageMatches != null) {
                for (i in pageMatches.indices) {
                    val (matchIdx, match) = pageMatches[i]
                    val p = if (matchIdx == activeMatchIndex) activeMatchPaint else matchPaint
                    for (bound in match.bounds) {
                        pageRectToView(page, part, bound, left, top, w, h, highlightRect)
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
                    pageRectToView(page, part, bound, left, top, w, h, highlightRect)
                    if (highlightRect.right > left && highlightRect.left < left + w &&
                        highlightRect.bottom > top && highlightRect.top < top + h
                    ) {
                        canvas.drawRoundRect(highlightRect, cornerRadius, cornerRadius, selectionPaint)
                    }
                }
            }
            canvas.restoreToCount(savedClip)

            if (activeSelection != null && activeSelection.page == page) {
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

        // During a double-tap zoom animation, pre-render the FINAL target zoom level so razor-sharp
        // math/code/graph tiles are already finished when the 210ms animation completes.
        if (isAnimatingZoom && !fastMotion) {
            enqueuePredictiveZoomTarget(document, quality)
        }

        // Direction-aware deep sharp full-page prefetch bounded strictly by fullPageBudget so
        // neighbor prefetches can never evict currently visible full-page bitmaps.
        if (!fastMotion && !suppressTransientZoomRenders && zoom <= 1.001f) {
            val approxViewportBytes = (width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L) * 4L).coerceAtLeast(1L)
            val maxSharpPagesInBudget = (document.fullPageBudget.toLong() / approxViewportBytes).toInt()
            val allowedSharpNeighbors = (maxSharpPagesInBudget - 1 - visibleEntries.size).coerceIn(1, 7)
            if (mode == ReadingMode.CONTINUOUS && visiblePageBuffer.isNotEmpty()) {
                val first = visiblePageBuffer.first()
                val last = visiblePageBuffer.last()
                val sharpOffsets = if (readingDirection >= 0) {
                    intArrayOf(1, 2, -1, 3, 4, 5, -2)
                } else {
                    intArrayOf(-1, -2, 1, -3, -4, -5, 2)
                }
                var enqueuedNeighbors = 0
                for (delta in sharpOffsets) {
                    if (enqueuedNeighbors >= allowedSharpNeighbors) break
                    val target = if (delta > 0) last + delta else first + delta
                    if (target in g.rects.indices) {
                        enqueueSharpNeighbor(document, g.rects[target], target, -1)
                        enqueuedNeighbors++
                    }
                }
                val aheadPreview = if (readingDirection >= 0) last + 6 else first - 6
                if (aheadPreview in g.rects.indices && document.bestFullPageBitmap(aheadPreview) == null) {
                    enqueueRender(RenderKey(aheadPreview))
                }
            } else if (mode.isPaged && g.spreads.isNotEmpty()) {
                val sharpSlotOffsets = if (readingDirection >= 0) {
                    intArrayOf(1, 2, -1, 3, 4, 5, -2)
                } else {
                    intArrayOf(-1, -2, 1, -3, -4, -5, 2)
                }
                var enqueuedNeighbors = 0
                for (delta in sharpSlotOffsets) {
                    if (enqueuedNeighbors >= allowedSharpNeighbors) break
                    val slot = bookSlot + delta
                    if (slot in g.spreads.indices) {
                        val spread = g.spreads[slot]
                        val pagesInSpread = spread.pageIndices
                        if (enqueuedNeighbors + pagesInSpread.size > allowedSharpNeighbors && enqueuedNeighbors > 0) break
                        if (mode == ReadingMode.PAPER) {
                            enqueueSharpNeighbor(document, g.spreadBounds(slot), spread.primaryPage, spread.part)
                            enqueuedNeighbors += 1
                        } else {
                            pagesInSpread.forEach { enqueueSharpNeighbor(document, g.rects[it], it, -1) }
                            enqueuedNeighbors += pagesInSpread.size
                        }
                    }
                }
            }
        }

        if (!pinching || drawRequests.isNotEmpty()) {
            document.request(drawRequests)
        }
    }

    private fun hitLink(vx: Float, vy: Float): PdfLink? {
        val document = engine ?: return null
        val hit = viewToPage(vx, vy) ?: return null
        val (page, pt) = hit
        val links = document.cachedLinks(page) ?: return null
        if (links.isEmpty()) return null
        val (rect, part) = activePageLayout(page) ?: return null
        val w = (rect.width * zoom).coerceAtLeast(1f)
        val source = document.pages[page]
        val crop = document.cropFor(page, part)
        val slopPx = 6f * resources.displayMetrics.density
        val slopPage = slopPx * (source.width * crop.widthFraction) / w
        return links.firstOrNull { link ->
            pt.x >= link.bounds.left - slopPage &&
                pt.x <= link.bounds.right + slopPage &&
                pt.y >= link.bounds.top - slopPage &&
                pt.y <= link.bounds.bottom + slopPage
        }
    }

    internal fun highlightBoundsInView(highlightId: String): RectF? {
        val document = engine ?: return null
        for ((page, pageHighlights) in highlightsByPage) {
            val parsed = pageHighlights.firstOrNull { it.entity.id == highlightId } ?: continue
            val (rect, part) = activePageLayout(page) ?: return null
            val source = document.pages.getOrNull(page) ?: return null
            val w = (rect.width * zoom).coerceAtLeast(1f)
            val h = (rect.height * zoom).coerceAtLeast(1f)
            val left = (rect.left * zoom - x).toFloat()
            val top = (rect.top * zoom - y).toFloat()
            val union = RectF()
            val tmp = RectF()
            var init = false
            for (nr in parsed.rects) {
                val srcRect = RectF(nr.left * source.width, nr.top * source.height, nr.right * source.width, nr.bottom * source.height)
                pageRectToView(page, part, srcRect, left, top, w, h, tmp)
                if (!init) {
                    union.set(tmp)
                    init = true
                } else {
                    union.union(tmp)
                }
            }
            return if (init) union else null
        }
        return null
    }

    private fun hitHighlight(vx: Float, vy: Float): Pair<PdfHighlightEntity, RectF>? {
        val document = engine ?: return null
        val hit = viewToPage(vx, vy) ?: return null
        val (page, pt) = hit
        val pageHighlights = highlightsByPage[page] ?: return null
        if (pageHighlights.isEmpty()) return null
        val (rect, part) = activePageLayout(page) ?: return null
        val source = document.pages[page]
        val crop = document.cropFor(page, part)
        val w = (rect.width * zoom).coerceAtLeast(1f)
        val h = (rect.height * zoom).coerceAtLeast(1f)
        val left = (rect.left * zoom - x).toFloat()
        val top = (rect.top * zoom - y).toFloat()
        val slopPx = 6f * resources.displayMetrics.density
        val slopX = (slopPx * crop.widthFraction) / w
        val slopY = (slopPx * crop.heightFraction) / h
        val nx = (pt.x / source.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = (pt.y / source.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        for (idx in pageHighlights.lastIndex downTo 0) {
            val parsed = pageHighlights[idx]
            val matches = parsed.rects.any { r ->
                nx >= r.left - slopX && nx <= r.right + slopX && ny >= r.top - slopY && ny <= r.bottom + slopY
            }
            if (matches) {
                val union = RectF()
                val tmp = RectF()
                var init = false
                for (nr in parsed.rects) {
                    val srcRect = RectF(nr.left * source.width, nr.top * source.height, nr.right * source.width, nr.bottom * source.height)
                    pageRectToView(page, part, srcRect, left, top, w, h, tmp)
                    if (!init) {
                        union.set(tmp)
                        init = true
                    } else {
                        union.union(tmp)
                    }
                }
                return parsed.entity to union
            }
        }
        return null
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
        val g = geometry
        if (g != null && mode.isPaged && zoom <= 1.001f && width > 0 && g.spreads.isNotEmpty()) {
            val visual = (x / width).roundToInt().coerceIn(g.spreads.indices)
            bookSlot = g.slotForVisual(visual)
            bookPage = g.spreads[bookSlot].primaryPage
            x = visual * width.toDouble(); y = 0.0; gestureSlot = bookSlot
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
        if (zoom < ReaderGestureConfig.PINCH_SNAP_TO_FIT_THRESHOLD) applyZoom(1f, pinchFocusX, pinchFocusY)
        clamp(); report(true); invalidate()
    }

    private fun cancelGestureDetector(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        try {
            gestures.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    internal fun isInTurnTapZone(tapX: Float): Boolean {
        if (!tapZonesEnabled || !mode.isPaged || zoom > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD || width <= 0) {
            return false
        }
        val fracX = tapX / width.toFloat()
        return fracX < 0.28f || fracX > 0.72f
    }

    private fun handleConfirmedSingleTap(tapX: Float, tapY: Float) {
        tapClassifier.clearTapHistory()
        if (selection != null) {
            selection = null
            selectionAnchorPt = null
            notifySelectionBounds()
            onSelectionCleared?.invoke()
            invalidate()
            return
        }
        val tappedLink = hitLink(tapX, tapY)
        if (tappedLink != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onLinkTapped?.invoke(tappedLink)
            return
        }
        val tappedHighlight = hitHighlight(tapX, tapY)
        if (tappedHighlight != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onHighlightTapped?.invoke(tappedHighlight.first, tappedHighlight.second)
            return
        }
        if (tapZonesEnabled && mode.isPaged && zoom <= ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD && width > 0) {
            val fracX = tapX / width.toFloat()
            when {
                fracX < 0.28f -> {
                    if (rtl) stepForward() else stepBackward()
                    return
                }
                fracX > 0.72f -> {
                    if (rtl) stepBackward() else stepForward()
                    return
                }
            }
        }
        performClick()
    }

    private fun handleDoubleTap(tapX: Float, tapY: Float) {
        zoomAnimator?.cancel()
        zoomAnimator = null
        zoomTargetZoom = null
        scroller.forceFinished(true)
        val target = if (zoom > ReaderGestureConfig.ZOOM_ACTIVE_THRESHOLD) 1f else 2.5f
        if (!ValueAnimator.areAnimatorsEnabled()) {
            applyZoom(target, tapX, tapY)
            report(true)
            if (pendingGeometryRebuild && zoom <= 1.001f) applyGeometryUpdate()
        } else {
            val start = zoom
            val startX = x
            val startY = y
            // Pre-compute the exact final viewport so onDraw immediately renders the target
            // resolution tiles in parallel while the 210ms zoom animation plays, and interpolate
            // directly to (zoomTargetX, zoomTargetY) to prevent edge-clamping drift.
            val g = geometry
            var hasTarget = false
            if (g != null && g.rects.isNotEmpty()) {
                val rawX = ReadingGeometry.zoomOffset(startX, tapX, start, target)
                val rawY = ReadingGeometry.zoomOffset(startY, tapY, start, target)
                if (mode == ReadingMode.CONTINUOUS) {
                    zoomTargetX = rawX.coerceIn(0.0, (width * (target - 1)).toDouble().coerceAtLeast(0.0))
                    zoomTargetY = rawY.coerceIn(0.0, (g.documentHeight * target - height).coerceAtLeast(0.0))
                } else {
                    val bounds = g.spreadBounds(bookSlot)
                    zoomTargetX = ReadingGeometry.clampAxis(rawX, bounds.left * target, bounds.width.toDouble() * target, width.toFloat())
                    zoomTargetY = ReadingGeometry.clampAxis(rawY, bounds.top * target, bounds.height.toDouble() * target, height.toFloat())
                }
                zoomTargetZoom = target
                hasTarget = true
            }
            var wasCancelled = false
            zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 210
                interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                addUpdateListener { anim ->
                    val frac = anim.animatedValue as Float
                    val nextZoom = start + (target - start) * frac
                    if (hasTarget) {
                        zoom = nextZoom
                        x = startX + (zoomTargetX - startX) * frac
                        y = startY + (zoomTargetY - startY) * frac
                        clamp()
                        notifySelectionBounds()
                        report(false)
                        invalidate()
                    } else {
                        applyZoom(nextZoom, tapX, tapY)
                    }
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        val isCurrent = zoomAnimator === animation
                        if (isCurrent) {
                            zoomAnimator = null
                            zoomTargetZoom = null
                        }
                        if (!wasCancelled && isCurrent) {
                            report(true)
                            if (pendingGeometryRebuild && !touching && zoom <= 1.001f) {
                                applyGeometryUpdate()
                            }
                            invalidate()
                        }
                    }
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        wasCancelled = true
                        if (zoomAnimator === animation) {
                            zoomAnimator = null
                            zoomTargetZoom = null
                        }
                    }
                })
                start()
            }
        }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onLongPress(e: MotionEvent) {
            if (multiTouch || pinching || draggingHandle != Handle.NONE || tapClassifier.isDragging) return
            tapClassifier.onSuppress()
            cancelPendingSingleTap()
            val longPressedHighlight = hitHighlight(e.x, e.y)
            if (longPressedHighlight != null) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onHighlightLongPressed?.invoke(longPressedHighlight.first, longPressedHighlight.second)
                return
            }
            val hit = viewToPage(e.x, e.y) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPressPage?.invoke(hit.first, hit.second)
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (pinching || multiTouch || draggingHandle != Handle.NONE) return true
            if (mode == ReadingMode.CONTINUOUS || zoom > 1.001f) { x += distanceX; y += distanceY; clamp() }
            else if (e1 != null && abs(e2.x - e1.x) > abs(e2.y - e1.y)) { x += distanceX; clamp(paging = true) }
            notifySelectionBounds()
            report(false); postInvalidateOnAnimation(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (multiTouch || pinching || draggingHandle != Handle.NONE) return true
            if (mode.isPaged && zoom <= 1.001f && abs(velocityX) <= abs(velocityY)) return false
            flung = true
            val g = geometry ?: return true
            if (g.rects.isEmpty()) return true
            if (mode.isPaged && zoom <= 1.001f) {
                val visualDir = if (velocityX < 0) 1 else -1
                val targetVisual = (g.visualSlotFor(gestureSlot) + visualDir).coerceIn(g.spreads.indices)
                animateToSlot(g.slotForVisual(targetVisual))
            } else {
                val zoomed = zoom > 1.001f
                scroller.setFriction(
                    ViewConfiguration.getScrollFriction() *
                        if (zoomed) ReaderGestureConfig.PDF_ZOOMED_FRICTION_SCALE else ReaderGestureConfig.PDF_CONTINUOUS_FRICTION_SCALE,
                )
                val (flingVx, flingVy) = if (zoomed) {
                    ZoomPanMath.computeFlingVelocity(velocityX, velocityY)
                } else {
                    velocityX to velocityY
                }
                val minX: Int; val maxX: Int; val minY: Int; val maxY: Int
                if (mode == ReadingMode.CONTINUOUS) {
                    minX = 0; maxX = (width * (zoom - 1)).toInt().coerceAtLeast(0)
                    minY = 0; maxY = (g.documentHeight * zoom - height).toInt().coerceAtLeast(0)
                } else {
                    val bounds = g.spreadBounds(bookSlot)
                    minX = ReadingGeometry.clampAxis(Double.NEGATIVE_INFINITY, bounds.left * zoom, bounds.width.toDouble() * zoom, width.toFloat()).roundToInt()
                    maxX = ReadingGeometry.clampAxis(Double.POSITIVE_INFINITY, bounds.left * zoom, bounds.width.toDouble() * zoom, width.toFloat()).roundToInt()
                    minY = ReadingGeometry.clampAxis(Double.NEGATIVE_INFINITY, bounds.top * zoom, bounds.height.toDouble() * zoom, height.toFloat()).roundToInt()
                    maxY = ReadingGeometry.clampAxis(Double.POSITIVE_INFINITY, bounds.top * zoom, bounds.height.toDouble() * zoom, height.toFloat()).roundToInt()
                }
                val curX = x.roundToInt().coerceIn(minX, maxX)
                val curY = y.roundToInt().coerceIn(minY, maxY)
                val rawVx = -flingVx.roundToInt()
                val rawVy = -flingVy.roundToInt()
                val boundedVx = if ((curX <= minX && rawVx < 0) || (curX >= maxX && rawVx > 0)) 0 else rawVx
                val boundedVy = if ((curY <= minY && rawVy < 0) || (curY >= maxY && rawVy > 0)) 0 else rawVy
                if (boundedVx != 0 || boundedVy != 0) {
                    scroller.fling(curX, curY, boundedVx, boundedVy, minX, maxX, minY, maxY)
                    postInvalidateOnAnimation()
                } else {
                    flung = false
                }
            }
            return true
        }
    }).apply {
        // Double-tap and single-tap are handled strictly on ACTION_UP by ReaderTapClassifier so
        // starting a drag within the double-tap window never auto-unzooms or triggers the HUD.
        setOnDoubleTapListener(null)
    }

    private fun applyZoom(value: Float, focusX: Float, focusY: Float, previousFocusX: Float = focusX, previousFocusY: Float = focusY) {
        x = ReadingGeometry.zoomOffset(x, focusX, zoom, value, previousFocusX)
        y = ReadingGeometry.zoomOffset(y, focusY, zoom, value, previousFocusY)
        zoom = value
        clamp(); notifySelectionBounds(); report(false); invalidate()
    }

    private fun drawNormalizedStroke(
        canvas: Canvas,
        points: List<DrawingPoint>,
        crop: PageCrop,
        pageLeft: Float,
        pageTop: Float,
        pageW: Float,
        pageH: Float,
        strokeWidthPx: Float,
        colorArgb: Int,
    ) {
        if (points.isEmpty()) return
        val cw = crop.widthFraction.coerceAtLeast(0.05f)
        val ch = crop.heightFraction.coerceAtLeast(0.05f)
        if (points.size == 1) {
            val sx = pageLeft + ((points[0].x - crop.left) / cw) * pageW
            val sy = pageTop + ((points[0].y - crop.top) / ch) * pageH
            drawingDotPaint.color = colorArgb
            canvas.drawCircle(sx, sy, strokeWidthPx * 0.55f, drawingDotPaint)
            return
        }
        drawingPath.reset()
        var prevX = pageLeft + ((points[0].x - crop.left) / cw) * pageW
        var prevY = pageTop + ((points[0].y - crop.top) / ch) * pageH
        drawingPath.moveTo(prevX, prevY)
        for (i in 1 until points.size) {
            val curX = pageLeft + ((points[i].x - crop.left) / cw) * pageW
            val curY = pageTop + ((points[i].y - crop.top) / ch) * pageH
            val midX = (prevX + curX) * 0.5f
            val midY = (prevY + curY) * 0.5f
            drawingPath.quadTo(prevX, prevY, midX, midY)
            prevX = curX
            prevY = curY
        }
        drawingPath.lineTo(prevX, prevY)
        drawingStrokePaint.color = colorArgb
        drawingStrokePaint.strokeWidth = strokeWidthPx
        canvas.drawPath(drawingPath, drawingStrokePaint)
    }

    private fun viewToNormalizedPage(vx: Float, vy: Float): Pair<Int, DrawingPoint>? {
        val document = engine ?: return null
        val hit = viewToPage(vx, vy) ?: return null
        val source = document.pages.getOrNull(hit.first) ?: return null
        val nx = (hit.second.x / source.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = (hit.second.y / source.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return hit.first to DrawingPoint(nx, ny)
    }

    private fun viewToSpecificNormalizedPage(page: Int, vx: Float, vy: Float): DrawingPoint? {
        val document = engine ?: return null
        val pt = viewToSpecificPage(page, vx, vy) ?: return null
        val source = document.pages.getOrNull(page) ?: return null
        return DrawingPoint(
            x = (pt.x / source.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            y = (pt.y / source.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
        )
    }

    private fun eraseDrawingsAt(vx: Float, vy: Float) {
        val document = engine ?: return
        val hit = viewToNormalizedPage(vx, vy) ?: return
        val (page, pt) = hit
        val pageDrawings = drawingsByPage[page] ?: return
        val (rect, part) = activePageLayout(page) ?: return
        val crop = document.cropFor(page, part)
        val w = (rect.width * zoom).coerceAtLeast(1f)
        val eraserPx = 16f * resources.displayMetrics.density
        val radiusNorm = (eraserPx * crop.widthFraction) / w
        for (idx in pageDrawings.lastIndex downTo 0) {
            val parsed = pageDrawings[idx]
            if (parsed.entity.id in erasedIdsThisGesture) continue
            val hitRadius = max(radiusNorm, DrawingColors.sanitizeStrokeWidth(parsed.entity.strokeWidth) * 1.5f)
            if (DrawingCodec.hitsStroke(parsed.points, pt.x, pt.y, hitRadius)) {
                erasedIdsThisGesture += parsed.entity.id
                onEraseDrawingStroke?.invoke(parsed.entity.id)
            }
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Single-tap confirmation invokes performClick().
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (engine == null && geometry == null) return false
        if (drawingMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    multiTouch = false
                    finishPinch()
                    scroller.forceFinished(true)
                    cancelPendingSingleTap()
                    erasedIdsThisGesture.clear()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (drawingEraser) {
                        eraseDrawingsAt(event.x, event.y)
                    } else {
                        val hit = viewToNormalizedPage(event.x, event.y)
                        if (hit != null) {
                            activeStrokePage = hit.first
                            activeStrokePoints.clear()
                            activeStrokePoints += hit.second
                            invalidate()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Two fingers in draw mode switch cleanly to pinch-zoom / pan.
                    activeStrokePage = -1
                    activeStrokePoints.clear()
                    invalidate()
                    multiTouch = true
                    if (!pinching) beginPinch(event)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pinching) {
                        movePinch(event)
                    } else if (!multiTouch) {
                        if (drawingEraser) {
                            eraseDrawingsAt(event.x, event.y)
                        } else if (activeStrokePage >= 0) {
                            val pt = viewToSpecificNormalizedPage(activeStrokePage, event.x, event.y)
                            if (pt != null) {
                                val last = activeStrokePoints.lastOrNull()
                                if (last == null || hypot(pt.x - last.x, pt.y - last.y) >= 0.001f) {
                                    activeStrokePoints += pt
                                    invalidate()
                                }
                            }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(event.actionIndex)
                    if (lifted == pinchFirst || lifted == pinchSecond) beginPinch(event, event.actionIndex)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    touching = false
                    if (pinching) {
                        finishPinch()
                    } else if (!multiTouch && !drawingEraser && activeStrokePage >= 0 && activeStrokePoints.isNotEmpty()) {
                        val page = activeStrokePage
                        val committed = ArrayList(activeStrokePoints)
                        activeStrokePage = -1
                        activeStrokePoints.clear()
                        onDrawingStrokeFinished?.invoke(page, committed)
                        invalidate()
                    } else {
                        activeStrokePage = -1
                        activeStrokePoints.clear()
                    }
                    erasedIdsThisGesture.clear()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    finishPinch()
                    activeStrokePage = -1
                    activeStrokePoints.clear()
                    erasedIdsThisGesture.clear()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                finishPinch()
                draggingHandle = hitHandle(event.x, event.y)
                if (draggingHandle != Handle.NONE) {
                    val activeSel = selection
                    selectionAnchorPt = if (activeSel != null) {
                        val stationary = if (draggingHandle == Handle.START) activeSel.end else activeSel.start
                        PointF(stationary.x, stationary.y)
                    } else null
                    cancelPendingSingleTap()
                    tapClassifier.onSuppress()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                // Advance the scroller clock before checking whether a pan/scroll fling is still active,
                // so a fling that already hit an edge or settled doesn't look active with stale velocity.
                val scrollerStillMoving = !scroller.isFinished && scroller.computeScrollOffset()
                // Complete an interrupted page turn before a new tap/drag starts. Otherwise a tap
                // during the snap could be mistaken for a drag back toward the previous page.
                val g = geometry
                if (g != null && mode.isPaged && zoom <= 1.001f && scrollerStillMoving) {
                    x = g.visualSlotFor(bookSlot) * width.toDouble(); y = 0.0; invalidate()
                }
                val wasActivePanFling = flung && scrollerStillMoving &&
                    (mode == ReadingMode.CONTINUOUS || zoom > 1.001f) &&
                    scroller.currVelocity > ReaderGestureConfig.FLING_STOP_VELOCITY_THRESHOLD_PX_S
                scroller.forceFinished(true)
                multiTouch = false; flung = false; gestureSlot = bookSlot
                if (tapClassifier.onDown(event.x, event.y, event.eventTime, wasFlinging = wasActivePanFling)) {
                    cancelPendingSingleTap()
                }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (draggingHandle == Handle.NONE) {
                    if (!multiTouch) {
                        cancelPendingSingleTap()
                        tapClassifier.onMultiTouch()
                        cancelGestureDetector(event)
                    }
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
                            val anchorPt = selectionAnchorPt ?: if (draggingHandle == Handle.START) activeSelection.end else activeSelection.start
                            onDragSelection?.invoke(activeSelection.page, anchorPt, pt)
                        }
                    }
                    return true
                }
                if (pinching) {
                    movePinch(event)
                } else if (!multiTouch && tapClassifier.onMove(event.x, event.y)) {
                    cancelPendingSingleTap()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = event.getPointerId(event.actionIndex)
                if (lifted == pinchFirst || lifted == pinchSecond) beginPinch(event, event.actionIndex)
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                if (draggingHandle != Handle.NONE) {
                    draggingHandle = Handle.NONE
                    selectionAnchorPt = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                val wasPinching = pinching
                finishPinch()
                if (wasPinching) tapClassifier.recordZoomEnd(event.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (draggingHandle != Handle.NONE) {
                    draggingHandle = Handle.NONE
                    selectionAnchorPt = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                finishPinch()
                cancelPendingSingleTap()
                tapClassifier.onCancel(event.eventTime)
            }
        }
        if (!multiTouch) {
            gestures.onTouchEvent(event)
        }
        var tapNavigated = false
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val slotBeforeTap = bookSlot
            when (tapClassifier.onUp(event.x, event.y, event.eventTime, cancelled = flung)) {
                TapAction.DOUBLE_TAP -> {
                    cancelPendingSingleTap()
                    if (isInTurnTapZone(event.x)) {
                        handleConfirmedSingleTap(event.x, event.y)
                    } else {
                        handleDoubleTap(event.x, event.y)
                    }
                }
                TapAction.PENDING_SINGLE_TAP -> {
                    cancelPendingSingleTap()
                    if (selection != null || isInTurnTapZone(event.x) || hitLink(event.x, event.y) != null || hitHighlight(event.x, event.y) != null) {
                        // Immediate response for dismissing selection, tapping a link, or rapid tap-zone page turns
                        // (without waiting 260ms or accidentally zooming on rapid taps). When tap zones are OFF,
                        // isInTurnTapZone() is false so double-tap zoom works everywhere on the page.
                        handleConfirmedSingleTap(event.x, event.y)
                    } else {
                        pendingTapX = event.x
                        pendingTapY = event.y
                        postDelayed(pendingSingleTapRunnable, ReaderGestureConfig.DOUBLE_TAP_TIMEOUT_MS)
                    }
                }
                TapAction.NONE -> Unit
            }
            if (bookSlot != slotBeforeTap) tapNavigated = true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val g = geometry
            if (g != null && mode.isPaged && zoom <= 1.001f && !flung && !tapNavigated && zoomAnimator == null && width > 0 && g.spreads.isNotEmpty()) {
                val gestureVisual = g.visualSlotFor(gestureSlot)
                val displacement = x / width - gestureVisual
                val targetVisual = (if (abs(displacement) > .18f) gestureVisual + if (displacement > 0) 1 else -1 else gestureVisual)
                    .coerceIn(g.spreads.indices)
                animateToSlot(g.slotForVisual(targetVisual))
            }
            report(true)
            if (pendingGeometryRebuild && scroller.isFinished && zoom <= 1.001f && zoomAnimator == null) applyGeometryUpdate()
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun animateToSlot(requested: Int) {
        val g = geometry ?: return
        if (g.spreads.isEmpty()) return
        bookSlot = requested.coerceIn(g.spreads.indices)
        val spread = g.spreads[bookSlot]
        bookPage = spread.primaryPage
        val nextFraction = if (mode == ReadingMode.PAPER) PaperReadingLayout.fractionForPart(spread.part.coerceAtLeast(0)) else 0f
        if (anchor.page != bookPage || (mode == ReadingMode.PAPER && anchor.fraction != nextFraction)) {
            anchor = ReadingAnchor(bookPage, nextFraction)
        }
        val target = g.visualSlotFor(bookSlot) * width
        if (ValueAnimator.areAnimatorsEnabled()) {
            scroller.startScroll(x.toInt(), 0, target - x.toInt(), 0, 210)
        } else { x = target.toDouble(); y = 0.0 }
        report(true); postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            x = scroller.currX.toDouble(); y = scroller.currY.toDouble()
            clamp(mode.isPaged && zoom <= 1.001f)
            notifySelectionBounds()
            report(false); postInvalidateOnAnimation()
            if (scroller.isFinished) {
                report(true)
                if (pendingGeometryRebuild && !touching && zoom <= 1.001f) applyGeometryUpdate()
            }
        }
    }

    private fun report(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastProgressAt < 400) return
        lastProgressAt = now
        val g = geometry ?: return
        if (g.rects.isEmpty()) return
        val position = position()
        val finished = if (mode.isPaged) bookSlot == g.spreads.lastIndex
        else position.page == g.rects.lastIndex || y + height >= g.documentHeight * zoom - 2
        if (force && onPositionSettled != null) {
            onPositionSettled?.invoke(position, g.rects.size, finished)
        } else {
            onPosition?.invoke(position, g.rects.size, finished)
        }
        onVisiblePagesChanged?.invoke(visiblePages())
        contentDescription = app.dandelion.reader.i18n.tr("Page ${position.page + 1} of ${g.rects.size}", "Página ${position.page + 1} de ${g.rects.size}")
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
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id -> { stepForward(); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id -> { stepBackward(); true }
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id -> { if (rtl) stepBackward() else stepForward(); true }
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id -> { if (rtl) stepForward() else stepBackward(); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN -> { stepForward(); true }
        KeyEvent.KEYCODE_PAGE_UP -> { stepBackward(); true }
        KeyEvent.KEYCODE_DPAD_RIGHT -> { if (rtl) stepBackward() else stepForward(); true }
        KeyEvent.KEYCODE_DPAD_LEFT -> { if (rtl) stepForward() else stepBackward(); true }
        else -> super.onKeyDown(keyCode, event)
    }
    override fun onDetachedFromWindow() {
        scrubbing = false
        report(true); resetMotion()
        engine?.let {
            if (it.onRendered === rendered) it.onRendered = null
            if (it.onCropUpdated === geometryUpdated) it.onCropUpdated = null
            if (it.onGeometryUpdated === geometryUpdated) it.onGeometryUpdated = null
        }
        super.onDetachedFromWindow()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        engine?.onRendered = rendered
        engine?.onCropUpdated = geometryUpdated
        engine?.onGeometryUpdated = geometryUpdated
    }
}
