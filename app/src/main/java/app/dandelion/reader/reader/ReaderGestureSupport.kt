package app.dandelion.reader.reader

import kotlin.math.hypot
import kotlin.math.min

/**
 * Shared gesture tuning constants for both the PDF and Manga readers.
 *
 * Tuned to eliminate accidental taps/unzooms while panning zoomed content and to provide
 * responsive Mihon-style inertial momentum when flicking across zoomed pages.
 */
object ReaderGestureConfig {
    /** Maximum elapsed time between two taps to qualify as a double-tap. */
    const val DOUBLE_TAP_TIMEOUT_MS = 260L

    /** Maximum press duration for a single touch to qualify as a tap (not a hold/drag). */
    const val TAP_MAX_DURATION_MS = 260L

    /** Tight spatial radius (in dp) between first and second tap to prevent distant taps from unzooming. */
    const val DOUBLE_TAP_SLOP_DP = 44f

    /** Brief grace period after a pinch or double-tap finishes so stray follow-up touches don't misfire. */
    const val POST_ZOOM_TAP_COOLDOWN_MS = 220L

    /** Zoom level above which the page is considered actively zoomed (disables tap zones & page swipes). */
    const val ZOOM_ACTIVE_THRESHOLD = 1.025f

    /** Pinch release hysteresis: zoom levels below this snap cleanly back to 1x fit. */
    const val PINCH_SNAP_TO_FIT_THRESHOLD = 1.05f

    /** Minimum pointer release speed (px/s) required to trigger inertial pan momentum. */
    const val MIN_FLING_VELOCITY_PX_S = 140f

    /** Maximum capped fling speed (px/s) to guard against touchscreen velocity spikes. */
    const val MAX_FLING_VELOCITY_PX_S = 12_000f

    /** Remaining glide speed (px/s) above which a touch-down absorbs the fling instead of acting as a tap. */
    const val FLING_STOP_VELOCITY_THRESHOLD_PX_S = 80f

    /** Gentle velocity boost on brisk zoomed flicks for low-effort traversal across wide panels. */
    const val ZOOMED_FLING_VELOCITY_BOOST = 1.2f

    /** Speed threshold (px/s) above which the zoomed fling boost applies (keeps gentle nudges 1:1). */
    const val ZOOMED_FLING_BOOST_MIN_SPEED_PX_S = 380f

    /** Lower-than-default Compose exponential decay friction for silky zoomed pan momentum. */
    const val COMPOSE_ZOOMED_FLING_FRICTION = 0.62f

    /** OverScroller friction multiplier when zoomed in PdfReaderView. */
    const val PDF_ZOOMED_FRICTION_SCALE = 0.58f

    /** OverScroller friction multiplier for continuous 1x scrolling in PdfReaderView. */
    const val PDF_CONTINUOUS_FRICTION_SCALE = 0.85f
}

enum class TapAction {
    NONE,
    PENDING_SINGLE_TAP,
    DOUBLE_TAP,
}

/**
 * Deterministic tap / double-tap classifier shared by PDF and Manga readers.
 *
 * Key invariants:
 * - Double-tap is ONLY recognized on UP of a clean, stationary second tap (never on DOWN of a drag).
 * - Crossing touch slop, starting a pinch, stopping an active fling, or child consumption immediately
 *   clears tap history so dragging (including rapid repeated drags at page edges) can never trigger
 *   the HUD menu or auto-unzoom.
 * - Requires both tight time (260ms) and tight spatial slop (44dp) between consecutive taps.
 * - Enforces a brief post-zoom cooldown after pinching or double-tapping.
 */
class ReaderTapClassifier(
    private val touchSlopPx: Float,
    private val doubleTapSlopPx: Float,
    private val tapMaxDurationMs: Long = ReaderGestureConfig.TAP_MAX_DURATION_MS,
    private val doubleTapTimeoutMs: Long = ReaderGestureConfig.DOUBLE_TAP_TIMEOUT_MS,
    private val postZoomCooldownMs: Long = ReaderGestureConfig.POST_ZOOM_TAP_COOLDOWN_MS,
) {
    private var downTimeMs = 0L
    private var downX = 0f
    private var downY = 0f
    private var active = false
    private var movedPastSlop = false
    private var multiTouch = false
    private var absorbedFling = false
    private var suppressed = false

    private var lastTapUpTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastZoomEndTimeMs = Long.MIN_VALUE / 2

    val isDragging: Boolean get() = movedPastSlop
    val isMultiTouch: Boolean get() = multiTouch
    val didAbsorbFling: Boolean get() = absorbedFling

    /**
     * Begins tracking a new touch sequence.
     * Returns `true` if any pending single-tap timer should be cancelled immediately.
     */
    fun onDown(x: Float, y: Float, timeMs: Long, wasFlinging: Boolean): Boolean {
        downX = x
        downY = y
        downTimeMs = timeMs
        active = true
        movedPastSlop = false
        multiTouch = false
        absorbedFling = wasFlinging
        suppressed = false
        if (wasFlinging) {
            clearTapHistory()
            return true
        }
        return false
    }

    /**
     * Updates primary pointer movement.
     * Returns `true` on the transition past touch slop (caller should cancel any pending single-tap).
     */
    fun onMove(x: Float, y: Float): Boolean {
        if (!active) return false
        if (!movedPastSlop && hypot((x - downX).toDouble(), (y - downY).toDouble()) > touchSlopPx) {
            movedPastSlop = true
            clearTapHistory()
            return true
        }
        return false
    }

    /** Marks the active gesture as multi-touch (pinch). Caller should cancel any pending single-tap. */
    fun onMultiTouch() {
        multiTouch = true
        suppressed = true
        clearTapHistory()
    }

    /** Suppresses tap detection for the active gesture (e.g., long-press, handle drag, child click). */
    fun onSuppress() {
        suppressed = true
        clearTapHistory()
    }

    /** Records completion of a zoom interaction (pinch or double-tap) to apply the brief cooldown. */
    fun recordZoomEnd(timeMs: Long) {
        lastZoomEndTimeMs = timeMs
        clearTapHistory()
    }

    /** Evaluates tap / double-tap strictly on pointer UP. */
    fun onUp(x: Float, y: Float, timeMs: Long, cancelled: Boolean = false): TapAction {
        if (!active) return TapAction.NONE
        active = false

        if (multiTouch) {
            lastZoomEndTimeMs = timeMs
            clearTapHistory()
            return TapAction.NONE
        }
        if (cancelled || movedPastSlop || absorbedFling || suppressed) {
            clearTapHistory()
            return TapAction.NONE
        }
        if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > touchSlopPx) {
            clearTapHistory()
            return TapAction.NONE
        }
        if (timeMs - downTimeMs > tapMaxDurationMs) {
            clearTapHistory()
            return TapAction.NONE
        }
        if (timeMs - lastZoomEndTimeMs < postZoomCooldownMs) {
            clearTapHistory()
            return TapAction.NONE
        }

        val isDoubleTap = lastTapUpTimeMs > 0L &&
            (timeMs - lastTapUpTimeMs) <= doubleTapTimeoutMs &&
            hypot((x - lastTapX).toDouble(), (y - lastTapY).toDouble()) <= doubleTapSlopPx

        return if (isDoubleTap) {
            clearTapHistory()
            lastZoomEndTimeMs = timeMs
            TapAction.DOUBLE_TAP
        } else {
            lastTapUpTimeMs = timeMs
            lastTapX = x
            lastTapY = y
            TapAction.PENDING_SINGLE_TAP
        }
    }

    fun onCancel(timeMs: Long = 0L) {
        active = false
        if (multiTouch && timeMs > 0L) {
            lastZoomEndTimeMs = timeMs
        }
        clearTapHistory()
    }

    fun clearTapHistory() {
        lastTapUpTimeMs = 0L
    }
}

/** Pure zoom/pan/fling geometry math for Compose reader canvases. */
object ZoomPanMath {
    /**
     * Computes the fitted content size (width, height) inside a viewport for single or double-page spreads,
     * so panning clamps to actual page artwork rather than empty letterbox space.
     */
    fun fittedContentSize(
        viewportWidth: Float,
        viewportHeight: Float,
        pageDimensions: List<Pair<Int, Int>>,
    ): Pair<Float, Float> {
        if (viewportWidth <= 0f || viewportHeight <= 0f) return 0f to 0f
        if (pageDimensions.isEmpty()) return viewportWidth to viewportHeight
        if (pageDimensions.size == 1) {
            val (w, h) = pageDimensions[0]
            if (w <= 0 || h <= 0) return viewportWidth to viewportHeight
            val fit = min(viewportWidth / w.toFloat(), viewportHeight / h.toFloat())
            return (w * fit) to (h * fit)
        }
        // Double-page spread: two equal-weight halves side by side, each using ContentScale.Fit.
        val halfW = viewportWidth / 2f
        val leftDims = pageDimensions[0]
        val rightDims = pageDimensions[1]
        val leftW: Float
        val leftH: Float
        if (leftDims.first > 0 && leftDims.second > 0) {
            val fit = min(halfW / leftDims.first, viewportHeight / leftDims.second)
            leftW = leftDims.first * fit
            leftH = leftDims.second * fit
        } else {
            leftW = halfW
            leftH = viewportHeight
        }
        val rightW: Float
        val rightH: Float
        if (rightDims.first > 0 && rightDims.second > 0) {
            val fit = min(halfW / rightDims.first, viewportHeight / rightDims.second)
            rightW = rightDims.first * fit
            rightH = rightDims.second * fit
        } else {
            rightW = halfW
            rightH = viewportHeight
        }
        // In a 2-column Row where each page centers inside its half, the outer span runs from
        // the left edge of the left page to the right edge of the right page.
        val outerLeft = (halfW - leftW) / 2f
        val outerRight = halfW + (halfW + rightW) / 2f
        val combinedW = (outerRight - outerLeft).coerceIn(1f, viewportWidth)
        val combinedH = maxOf(leftH, rightH).coerceIn(1f, viewportHeight)
        return combinedW to combinedH
    }

    fun maxPan(contentSize: Float, viewportSize: Float, scale: Float): Float =
        ((contentSize * scale - viewportSize) / 2f).coerceAtLeast(0f)

    /**
     * Exact focal-point pinch translation for a center-pivoted graphicsLayer:
     * keeps the content point under [previousCentroid] anchored under [currentCentroid] as scale changes.
     */
    fun pinchTranslation(
        currentTranslation: Float,
        oldScale: Float,
        newScale: Float,
        previousCentroid: Float,
        currentCentroid: Float,
        viewportCenter: Float,
    ): Float {
        if (oldScale <= 0f) return currentTranslation
        val ratio = newScale / oldScale
        return currentTranslation * ratio +
            (currentCentroid - viewportCenter) -
            (previousCentroid - viewportCenter) * ratio
    }

    /** Computes center-pivoted translation that zooms into [tapCoord] at [targetScale]. */
    fun doubleTapTranslation(
        tapCoord: Float,
        viewportCenter: Float,
        targetScale: Float,
        maxPan: Float,
    ): Float = ((viewportCenter - tapCoord) * (targetScale - 1f)).coerceIn(-maxPan, maxPan)

    /**
     * Computes direction-preserving, spike-clamped, softly boosted fling velocity for zoomed panning.
     */
    fun computeFlingVelocity(vx: Float, vy: Float): Pair<Float, Float> {
        if (!vx.isFinite() || !vy.isFinite()) return 0f to 0f
        val speed = hypot(vx.toDouble(), vy.toDouble()).toFloat()
        if (speed < ReaderGestureConfig.MIN_FLING_VELOCITY_PX_S) return 0f to 0f
        val boost = if (speed > ReaderGestureConfig.ZOOMED_FLING_BOOST_MIN_SPEED_PX_S) {
            ReaderGestureConfig.ZOOMED_FLING_VELOCITY_BOOST
        } else {
            1f
        }
        val targetSpeed = (speed * boost).coerceAtMost(ReaderGestureConfig.MAX_FLING_VELOCITY_PX_S)
        val factor = targetSpeed / speed
        return (vx * factor) to (vy * factor)
    }

    /** 1D variant for horizontal-only zoomed Webtoon fling momentum. */
    fun computeAxisFlingVelocity(v: Float): Float {
        if (!v.isFinite()) return 0f
        val speed = kotlin.math.abs(v)
        if (speed < ReaderGestureConfig.MIN_FLING_VELOCITY_PX_S) return 0f
        val boost = if (speed > ReaderGestureConfig.ZOOMED_FLING_BOOST_MIN_SPEED_PX_S) {
            ReaderGestureConfig.ZOOMED_FLING_VELOCITY_BOOST
        } else {
            1f
        }
        val targetSpeed = (speed * boost).coerceAtMost(ReaderGestureConfig.MAX_FLING_VELOCITY_PX_S)
        return if (v < 0f) -targetSpeed else targetSpeed
    }
}
