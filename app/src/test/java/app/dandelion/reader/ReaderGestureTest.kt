package app.dandelion.reader

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.reader.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.abs
import kotlin.math.hypot

class ReaderGestureTest {

    @Test
    fun `single tap confirms cleanly while slow hold is rejected`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        assertFalse(classifier.onDown(500f, 500f, timeMs = 1000L, wasFlinging = false))
        assertFalse(classifier.onMove(506f, 504f))
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(506f, 504f, timeMs = 1060L))

        // Holding finger longer than tapMaxDurationMs is not a tap.
        assertFalse(classifier.onDown(500f, 500f, timeMs = 2000L, wasFlinging = false))
        assertEquals(TapAction.NONE, classifier.onUp(502f, 502f, timeMs = 2400L))
    }

    @Test
    fun `double tap fires strictly on UP within time and tight spatial slop`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        classifier.onDown(400f, 400f, timeMs = 1000L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(402f, 401f, timeMs = 1040L))

        // Second tap within 150ms and 10px fires DOUBLE_TAP on UP (never on DOWN).
        assertFalse(classifier.onDown(408f, 405f, timeMs = 1150L, wasFlinging = false))
        assertEquals(TapAction.DOUBLE_TAP, classifier.onUp(410f, 406f, timeMs = 1190L))
    }

    @Test
    fun `starting a drag right after a tap cancels pending tap and never triggers double tap unzoom`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        // Tap 1
        classifier.onDown(400f, 400f, timeMs = 1000L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(400f, 400f, timeMs = 1040L))

        // 100ms later, user touches down at the same spot and starts dragging.
        assertFalse(classifier.onDown(402f, 402f, timeMs = 1140L, wasFlinging = false))
        assertTrue("Crossing touch slop must cancel pending single tap", classifier.onMove(440f, 405f))
        assertTrue(classifier.isDragging)
        assertEquals(TapAction.NONE, classifier.onUp(620f, 410f, timeMs = 1280L))
    }

    @Test
    fun `rapid consecutive drags to the edge never trigger menu tap or double tap unzoom`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        var t = 1000L
        repeat(6) {
            classifier.onDown(900f, 600f, timeMs = t, wasFlinging = false)
            assertTrue(classifier.onMove(840f, 600f))
            assertEquals(TapAction.NONE, classifier.onUp(720f, 600f, timeMs = t + 70L))
            t += 120L // Only 50ms gap between consecutive drags!
        }
    }

    @Test
    fun `two distant taps within double tap timeout do not accidentally unzoom`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        classifier.onDown(120f, 500f, timeMs = 1000L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(120f, 500f, timeMs = 1040L))

        // Second tap 600px away (>> 132px doubleTapSlopPx) within 150ms must NOT double-tap!
        classifier.onDown(720f, 500f, timeMs = 1140L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(720f, 500f, timeMs = 1180L))
    }

    @Test
    fun `post zoom cooldown ignores immediate stray taps after double tap or pinch`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        // Double tap at t=1190ms sets lastZoomEndTimeMs = 1190L.
        classifier.onDown(500f, 500f, timeMs = 1000L, wasFlinging = false)
        classifier.onUp(500f, 500f, timeMs = 1040L)
        classifier.onDown(502f, 502f, timeMs = 1150L, wasFlinging = false)
        assertEquals(TapAction.DOUBLE_TAP, classifier.onUp(502f, 502f, timeMs = 1190L))

        // Immediate stray tap 120ms later is absorbed by post-zoom cooldown.
        classifier.onDown(502f, 502f, timeMs = 1270L, wasFlinging = false)
        assertEquals(TapAction.NONE, classifier.onUp(502f, 502f, timeMs = 1310L))

        // Deliberate tap after cooldown (>220ms) succeeds normally.
        classifier.onDown(502f, 502f, timeMs = 1460L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(502f, 502f, timeMs = 1500L))
    }

    @Test
    fun `multi touch pinch suppresses tap and enforces post pinch cooldown`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        classifier.onDown(400f, 400f, timeMs = 1000L, wasFlinging = false)
        classifier.onMultiTouch()
        assertEquals(TapAction.NONE, classifier.onUp(405f, 402f, timeMs = 1120L))

        // Stray touch 100ms after pinch finishes must not trigger menu or double-tap.
        classifier.onDown(405f, 402f, timeMs = 1180L, wasFlinging = false)
        assertEquals(TapAction.NONE, classifier.onUp(405f, 402f, timeMs = 1220L))

        // Intentional tap after cooldown works.
        classifier.onDown(405f, 402f, timeMs = 1380L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(405f, 402f, timeMs = 1420L))
    }

    @Test
    fun `tapping to stop an active fling does not open menu or arm double tap`() {
        val classifier = ReaderTapClassifier(touchSlopPx = 24f, doubleTapSlopPx = 132f)

        assertTrue(classifier.onDown(500f, 500f, timeMs = 1000L, wasFlinging = true))
        assertEquals(TapAction.NONE, classifier.onUp(500f, 500f, timeMs = 1050L))

        // Following tap 100ms later is a fresh first tap, NOT a double-tap!
        classifier.onDown(500f, 500f, timeMs = 1150L, wasFlinging = false)
        assertEquals(TapAction.PENDING_SINGLE_TAP, classifier.onUp(500f, 500f, timeMs = 1190L))
    }

    @Test
    fun `fitted content bounds clamp panning to actual artwork rather than black letterbox void`() {
        // Portrait phone (1080x2400) displaying a wide landscape splash page (1600x1000).
        val (cw, ch) = ZoomPanMath.fittedContentSize(1080f, 2400f, listOf(1600 to 1000))
        assertEquals(1080f, cw, 0.01f)
        assertEquals(675f, ch, 0.01f)

        // At 2.25x zoom, height is 1518.75 < 2400 so vertical pan must stay centered (maxY == 0),
        // while horizontal pan spans full zoomed width.
        assertEquals(675f, ZoomPanMath.maxPan(cw, 1080f, 2.25f), 0.01f)
        assertEquals(0f, ZoomPanMath.maxPan(ch, 2400f, 2.25f), 0.01f)

        // Double-page spread in landscape (2400x1080) with two portrait pages (800x1200).
        val (dw, dh) = ZoomPanMath.fittedContentSize(2400f, 1080f, listOf(800 to 1200, 800 to 1200))
        assertTrue(dw in 1400f..2400f)
        assertEquals(1080f, dh, 0.01f)
    }

    @Test
    fun `focal point pinch translation keeps content point under fingers invariant`() {
        val viewportCenter = 540f
        val oldScale = 1.5f
        val newScale = 3.0f
        val oldTx = -120f
        val prevCentroid = 300f
        val currCentroid = 360f

        val contentPointBefore = (prevCentroid - viewportCenter - oldTx) / oldScale
        val newTx = ZoomPanMath.pinchTranslation(oldTx, oldScale, newScale, prevCentroid, currCentroid, viewportCenter)
        val contentPointAfter = (currCentroid - viewportCenter - newTx) / newScale

        assertEquals(contentPointBefore, contentPointAfter, 0.001f)
    }

    @Test
    fun `fling velocity drops micro noise boosts brisk flicks and preserves 2D angle`() {
        // Below min threshold -> zeroed.
        assertEquals(0f to 0f, ZoomPanMath.computeFlingVelocity(50f, 60f))

        // Gentle nudge below boost threshold -> 1:1 unchanged.
        val (gx, gy) = ZoomPanMath.computeFlingVelocity(200f, 150f)
        assertEquals(200f, gx, 0.01f)
        assertEquals(150f, gy, 0.01f)

        // Brisk diagonal flick -> boosted by 1.2x with identical angle.
        val (bx, by) = ZoomPanMath.computeFlingVelocity(1500f, -2000f)
        val rawSpeed = hypot(1500.0, -2000.0).toFloat()
        val boostedSpeed = hypot(bx.toDouble(), by.toDouble()).toFloat()
        assertEquals(rawSpeed * ReaderGestureConfig.ZOOMED_FLING_VELOCITY_BOOST, boostedSpeed, 0.5f)
        assertEquals(-2000f / 1500f, by / bx, 0.0001f)

        // Extreme spike -> capped cleanly.
        val (cx, cy) = ZoomPanMath.computeFlingVelocity(30_000f, 40_000f)
        assertEquals(ReaderGestureConfig.MAX_FLING_VELOCITY_PX_S, hypot(cx.toDouble(), cy.toDouble()).toFloat(), 1f)
        assertTrue(abs(ZoomPanMath.computeAxisFlingVelocity(-25_000f)) <= ReaderGestureConfig.MAX_FLING_VELOCITY_PX_S)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h1920dp-mdpi")
class PdfReaderViewGestureTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun createBoundView(mode: ReadingMode = ReadingMode.BOOK): PdfReaderView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return PdfReaderView(activity).also { view ->
            activity.setContentView(view)
            shadowOf(Looper.getMainLooper()).idle()
            view.bindGeometryForTest(List(6) { PageSize(600f, 900f) }, readingMode = mode)
        }
    }

    private fun tap(view: View, x: Float, y: Float, downTime: Long, durationMs: Long = 35L) {
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + durationMs, MotionEvent.ACTION_UP, x, y, 0)
        try {
            view.onTouchEvent(down)
            view.onTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun drag(view: View, startX: Float, startY: Float, endX: Float, endY: Float, downTime: Long, durationMs: Long = 100L, steps: Int = 8) {
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0)
        try {
            view.onTouchEvent(down)
            for (i in 1..steps) {
                val frac = i / steps.toFloat()
                val t = downTime + (durationMs * frac).toLong()
                val move = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE, startX + (endX - startX) * frac, startY + (endY - startY) * frac, 0)
                try { view.onTouchEvent(move) } finally { move.recycle() }
            }
            val up = MotionEvent.obtain(downTime, downTime + durationMs, MotionEvent.ACTION_UP, endX, endY, 0)
            try { view.onTouchEvent(up) } finally { up.recycle() }
        } finally {
            down.recycle()
        }
    }

    private fun pinch(view: View, cx: Float, cy: Float, startHalfSpan: Float, endHalfSpan: Float, downTime: Long) {
        fun dispatch(action: Int, time: Long, halfSpan: Float, pointers: Int) {
            val props = Array(pointers) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(pointers) { i ->
                MotionEvent.PointerCoords().apply {
                    x = cx + if (i == 0) -halfSpan else halfSpan
                    y = cy
                    pressure = 1f
                    size = 1f
                }
            }
            val ev = MotionEvent.obtain(downTime, time, action, pointers, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
            try { view.onTouchEvent(ev) } finally { ev.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN, downTime, startHalfSpan, 1)
        dispatch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), downTime + 15L, startHalfSpan, 2)
        for (i in 1..6) {
            val span = startHalfSpan + (endHalfSpan - startHalfSpan) * (i / 6f)
            dispatch(MotionEvent.ACTION_MOVE, downTime + 15L + i * 15L, span, 2)
        }
        dispatch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), downTime + 120L, endHalfSpan, 2)
        dispatch(MotionEvent.ACTION_UP, downTime + 140L, endHalfSpan, 1)
    }

    @Test
    fun `double tap zooms and subsequent drags to the edge never open menu or auto unzoom`() {
        val view = createBoundView(ReadingMode.BOOK)
        var hudToggles = 0
        view.onTap = { hudToggles++ }

        // Double tap at center zooms to 2.5x without toggling HUD.
        tap(view, 540f, 960f, downTime = 1000L)
        tap(view, 540f, 960f, downTime = 1120L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

        assertTrue("Double tap should zoom in (zoom=${view.zoom})", view.zoom > 2.0f)
        assertEquals("Double tap must not toggle HUD", 0, hudToggles)

        // Drag repeatedly toward the edge (rapid consecutive drags within 120ms).
        var t = 1600L
        repeat(5) {
            drag(view, startX = 850f, startY = 960f, endX = 200f, endY = 960f, downTime = t, durationMs = 70L)
            t += 110L
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

        assertTrue("Dragging to the edge must NEVER auto-unzoom (zoom=${view.zoom})", view.zoom > 2.0f)
        assertEquals("Dragging while zoomed must NEVER pop up the HUD menu", 0, hudToggles)
        assertEquals("Dragging while zoomed must NOT turn page", 0, view.position().page)

        // Even a single tap followed 90ms later by a drag must NOT unzoom or show HUD.
        tap(view, 540f, 960f, downTime = 2600L)
        drag(view, startX = 540f, startY = 960f, endX = 320f, endY = 960f, downTime = 2720L, durationMs = 80L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))

        assertTrue("Tap followed quickly by a drag must NOT auto-unzoom (zoom=${view.zoom})", view.zoom > 2.0f)
        assertEquals("Tap cancelled by drag must NOT pop up HUD", 0, hudToggles)

        // Let the low-friction zoomed momentum fling finish settling, then a deliberate standalone single tap toggles HUD.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1800))
        tap(view, 540f, 960f, downTime = 5000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals("Deliberate single tap after fling settles should toggle HUD", 1, hudToggles)

        // Deliberate double-tap cleanly unzooms back to 1x without toggling HUD.
        tap(view, 540f, 960f, downTime = 5800L)
        tap(view, 540f, 960f, downTime = 5920L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1f, view.zoom, 0.01f)
        assertEquals(1, hudToggles)
    }

    @Test
    fun `pinch zoom suppresses menu tap and ignores immediate follow up stray taps`() {
        val view = createBoundView(ReadingMode.BOOK)
        var hudToggles = 0
        view.onTap = { hudToggles++ }

        pinch(view, cx = 540f, cy = 960f, startHalfSpan = 100f, endHalfSpan = 260f, downTime = 1000L)
        assertTrue("Pinch should zoom in (zoom=${view.zoom})", view.zoom > 2.0f)

        // Stray tap 100ms after pinch release must be ignored by cooldown.
        tap(view, 540f, 960f, downTime = 1220L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals("Pinch and immediate stray tap must not toggle HUD", 0, hudToggles)
        assertTrue("Stray tap after pinch must not unzoom", view.zoom > 2.0f)

        // Deliberate tap well after cooldown opens HUD cleanly.
        tap(view, 540f, 960f, downTime = 1800L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals("Deliberate tap after cooldown should toggle HUD", 1, hudToggles)
    }

    @Test
    fun `tapping left or right edge while zoomed does not turn page`() {
        val view = createBoundView(ReadingMode.BOOK)
        var hudToggles = 0
        view.onTap = { hudToggles++ }

        // Zoom in first.
        tap(view, 540f, 960f, downTime = 1000L)
        tap(view, 540f, 960f, downTime = 1120L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertTrue(view.zoom > 2.0f)

        // Tap right tap zone (88%) while zoomed -> stays on page 0 (does not flip page & reset zoom).
        tap(view, 950f, 960f, downTime = 1800L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals(0, view.position().page)
        assertTrue(view.zoom > 2.0f)
        assertEquals(1, hudToggles)
    }

    @Test
    fun `tapping to catch an active zoomed fling stops motion without opening HUD or arming double tap`() {
        val view = createBoundView(ReadingMode.BOOK)
        var hudToggles = 0
        view.onTap = { hudToggles++ }

        // Double tap to zoom to 2.5x.
        tap(view, 540f, 960f, downTime = 1000L)
        tap(view, 540f, 960f, downTime = 1120L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertTrue(view.zoom > 2.0f)

        // Brisk flick starts zoomed momentum fling.
        drag(view, startX = 900f, startY = 960f, endX = 400f, endY = 960f, downTime = 1800L, durationMs = 70L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))

        // Tapping while fling is still gliding catches/stops it without opening HUD.
        tap(view, 540f, 960f, downTime = 1950L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals("Catching an active fling must not toggle HUD", 0, hudToggles)
        assertTrue(view.zoom > 2.0f)

        // Now that the fling is stopped, a deliberate single tap toggles HUD cleanly.
        tap(view, 540f, 960f, downTime = 2400L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals("Standalone tap after fling stops should toggle HUD", 1, hudToggles)
    }

    @Test
    fun `live slider scrub updates viewport immediately without prematurely persisting or marking finished`() {
        for (mode in listOf(ReadingMode.CONTINUOUS, ReadingMode.BOOK, ReadingMode.BOOK_RTL)) {
            val view = createBoundView(mode)
            val persistedPages = mutableListOf<Triple<Int, Int, Boolean>>()
            val visibleHistory = mutableListOf<List<Int>>()
            view.onPosition = { anchor, count, finished -> persistedPages += Triple(anchor.page, count, finished) }
            view.onVisiblePagesChanged = { visibleHistory += it }

            // Scrub across pages including brushing the last page (index 5), then back to page 1.
            view.scrubTo(2)
            assertEquals("Viewport should move to page 2 during scrub ($mode)", 2, view.position().page)
            assertEquals("Page 3 of 6", view.contentDescription)
            assertEquals(listOf(2), visibleHistory.last())

            view.scrubTo(5)
            assertEquals("Viewport should move to last page during scrub ($mode)", 5, view.position().page)
            assertEquals("Page 6 of 6", view.contentDescription)

            view.scrubTo(1)
            assertEquals("Viewport should move back to page 1 during scrub ($mode)", 1, view.position().page)
            assertTrue("Scrubbing must not prematurely fire onPosition/persist ($mode)", persistedPages.isEmpty())

            // Releasing on page 1 persists once and does NOT mark finished.
            view.finishScrub(1)
            assertEquals("finishScrub should persist exactly once ($mode)", 1, persistedPages.size)
            assertEquals(1, persistedPages.single().first)
            assertFalse("Brushing last page mid-scrub must not mark book finished ($mode)", persistedPages.single().third)
        }
    }

    @Test
    fun `rapid tap-zone taps turn pages immediately when enabled and still double-tap zoom when disabled`() {
        val withZones = createBoundView(ReadingMode.BOOK)
        withZones.setTapZonesEnabled(true)
        tap(withZones, 950f, 960f, downTime = 1000L)
        assertEquals("First right-zone tap turns immediately without 260ms delay", 1, withZones.position().page)
        tap(withZones, 950f, 960f, downTime = 1100L)
        assertEquals("Second rapid right-zone tap turns to page 2 without double-tap zooming", 2, withZones.position().page)
        tap(withZones, 950f, 960f, downTime = 1200L)
        assertEquals("Third rapid right-zone tap turns to page 3", 3, withZones.position().page)
        assertEquals("Rapid tap-zone turns must not zoom", 1f, withZones.zoom, 0.01f)

        val withoutZones = createBoundView(ReadingMode.BOOK)
        withoutZones.setTapZonesEnabled(false)
        tap(withoutZones, 950f, 960f, downTime = 1000L)
        tap(withoutZones, 950f, 960f, downTime = 1110L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals("With tap zones off, right-edge double-tap stays on page 0", 0, withoutZones.position().page)
        assertTrue("With tap zones off, right-edge double-tap zooms in", withoutZones.zoom > 2.0f)
    }
}
