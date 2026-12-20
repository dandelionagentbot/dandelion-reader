package app.dandelion.reader

import androidx.compose.runtime.MonotonicFrameClock
import app.dandelion.reader.ui.SmoothPullToRefreshState
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PullToRefreshTest {
    private class SteppingFrameClock(private val stepNanos: Long = 16_000_000L) : MonotonicFrameClock {
        private var currentNanos = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            kotlinx.coroutines.yield()
            currentNanos += stepNanos
            return onFrame(currentNanos)
        }
    }

    @Test fun `release while refreshing settles smoothly to threshold without upward jitter`() = runBlocking(SteppingFrameClock()) {
        var refreshing = true
        val state = SmoothPullToRefreshState(isRefreshingNow = { refreshing })
        state.snapTo(1.35f)

        val observed = mutableListOf<Float>()
        val job = launch { state.animateToHidden() }
        // Step through animation: distanceFraction must never dip below 1.0f (no upward bounce).
        var minSeen = state.distanceFraction
        while (job.isActive) {
            observed += state.distanceFraction
            if (state.distanceFraction < minSeen) minSeen = state.distanceFraction
            kotlinx.coroutines.yield()
        }
        job.join()

        assertTrue("Spinner dipped below threshold ($minSeen), causing up-then-down jitter", minSeen >= 0.999f)
        assertEquals(1f, state.distanceFraction, 0.002f)

        // When refresh finishes, spinner glides cleanly back up to 0f.
        refreshing = false
        state.animateToHidden()
        assertEquals(0f, state.distanceFraction, 0.002f)
    }

    @Test fun `cancelled pull below threshold returns cleanly to hidden`() = runBlocking(SteppingFrameClock()) {
        val state = SmoothPullToRefreshState(isRefreshingNow = { false })
        state.snapTo(0.65f)

        state.animateToHidden()
        assertEquals(0f, state.distanceFraction, 0.002f)
    }

    @Test fun `fast refresh finishing mid-settle still returns to hidden instead of sticking`() = runBlocking(SteppingFrameClock()) {
        var refreshing = true
        val state = SmoothPullToRefreshState(isRefreshingNow = { refreshing })
        state.snapTo(1.25f)

        val job = launch { state.animateToHidden() }
        // Simulate a fast server completing before recomposition even calls update().
        kotlinx.coroutines.yield()
        refreshing = false
        job.join()

        assertEquals(0f, state.distanceFraction, 0.002f)
    }

    @Test fun `duplicate animateToThreshold call does not cancel in-flight settle`() = runBlocking(SteppingFrameClock()) {
        val state = SmoothPullToRefreshState(isRefreshingNow = { true })
        state.snapTo(1.2f)

        val releaseJob = launch { state.animateToHidden() }
        kotlinx.coroutines.yield()
        // Compose update() arrives one frame later and invokes animateToThreshold().
        state.animateToThreshold()
        releaseJob.join()

        assertFalse(releaseJob.isCancelled)
        assertEquals(1f, state.distanceFraction, 0.002f)
    }
}
