package app.dandelion.reader.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * Material 3's PullToRefreshModifierNode.onRelease() invokes onRefresh() and immediately calls
 * state.animateToHidden() before Compose recomposes with isRefreshing = true. That transient
 * animateToHidden() moves the indicator upward and imparts negative velocity before
 * animateToThreshold() takes over, causing an up-then-down jitter.
 *
 * When a refresh was synchronously started inside onRefresh() ([isRefreshingNow] is already true),
 * this state redirects that release call directly to [animateToThreshold] and uses critically
 * damped springs so every pull-to-refresh follows a clean down -> settle -> up path.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
internal class SmoothPullToRefreshState(
    private val isRefreshingNow: () -> Boolean,
    initialValue: Float = 0f,
) : PullToRefreshState {
    private val anim = Animatable(initialValue)

    private val settleSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    override val distanceFraction: Float
        get() = anim.value

    override val isAnimating: Boolean
        get() = anim.isRunning

    override suspend fun animateToThreshold() {
        if (anim.targetValue == 1f && anim.isRunning) return
        if (anim.value != 1f) {
            anim.animateTo(
                targetValue = 1f,
                animationSpec = settleSpec,
                initialVelocity = 0f,
            )
        }
        if (!isRefreshingNow()) {
            animateToHiddenInternal()
        }
    }

    override suspend fun animateToHidden() {
        if (isRefreshingNow()) {
            animateToThreshold()
            return
        }
        animateToHiddenInternal()
    }

    private suspend fun animateToHiddenInternal() {
        if (anim.targetValue == 0f && (anim.isRunning || anim.value == 0f)) return
        anim.animateTo(
            targetValue = 0f,
            animationSpec = settleSpec,
            initialVelocity = 0f,
        )
    }

    override suspend fun snapTo(targetValue: Float) {
        anim.snapTo(targetValue)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSmoothPullToRefreshState(
    isRefreshing: Boolean,
    isRefreshingNow: () -> Boolean,
): PullToRefreshState {
    val latestIsRefreshingNow by rememberUpdatedState(isRefreshingNow)
    val state = remember { SmoothPullToRefreshState(isRefreshingNow = { latestIsRefreshingNow() }) }
    LaunchedEffect(isRefreshing) {
        if (!isRefreshing && state.distanceFraction > 0f && !state.isAnimating) {
            state.animateToHidden()
        }
    }
    return state
}
