package io.github.libreluoka.naruru.ui

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.ui.theme.SmoothCornerShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

internal fun backDestination(screen: ManagerScreen): NavRoute = when (screen) {
    NavRoute.StartupDetails, NavRoute.AdbTcpDetails -> NavRoute.Settings
    else -> NavRoute.Home
}

private const val PreviewFraction = .35f
private const val BackDuration = 240

// The outgoing page stays opaque while the finger is down. Only the exposed
// edges reveal the parent. Cross-fading both sets of text makes them unreadable.
internal fun backExit(direction: Int) =
    slideOutHorizontally(tween(BackDuration, easing = LinearEasing)) { direction * it / 4 } +
        scaleOut(tween(BackDuration, easing = LinearEasing), targetScale = .84f) +
        fadeOut(tween(150, delayMillis = 90))

@Composable
internal fun AnimatedVisibilityScope.backCorners(): Modifier {
    val radius = transition.animateDp(transitionSpec = { tween(90, easing = LinearEasing) }, label = "back corners") {
        if (it == EnterExitState.PostExit) 32.dp else 0.dp
    }
    return Modifier.graphicsLayer {
        clip = radius.value > 0.dp
        if (clip) shape = SmoothCornerShape(radius.value)
    }
}

// SeekableTransitionState accepts a spec but no initial velocity. Sample the spring
// over the remaining distance so a fling continues with its release velocity.
internal fun releaseSpring(speed: Float, remaining: Float = 1f): TweenSpec<Float> {
    val velocity = (speed * PreviewFraction / remaining.coerceAtLeast(.01f)).coerceIn(0f, 12f)
    val spring = FloatSpringSpec(dampingRatio = 1f, stiffness = 550f + 80f * velocity)
    val duration = spring.getDurationNanos(0f, 1f, velocity)
    return tween(durationMillis = (duration / 1_000_000).toInt(), easing = { fraction ->
        if (fraction >= 1f) 1f else spring.getValueFromNanos((duration * fraction).toLong(), 0f, 1f, velocity)
    })
}

@Composable
private fun BackGesture(
    enabled: Boolean,
    preview: suspend (BackEventCompat) -> Unit,
    cancel: suspend () -> Unit,
    commit: (Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(enabled) { events ->
        val velocity = VelocityTracker()
        var dragged = false
        try {
            events.conflate().collect { event ->
                velocity.addPosition(SystemClock.uptimeMillis(), Offset(event.progress, 0f))
                dragged = true
                preview(event)
            }
        } catch (cancelled: CancellationException) {
            if (dragged) scope.launch { cancel() }
            throw cancelled
        }
        // A hardware back press completes the flow without progress events.
        commit(if (dragged) velocity.calculateVelocity().x else 0f)
    }
}

@Composable
internal fun <T> backTransition(
    screen: T,
    parent: T,
    enabled: Boolean,
    onEdge: (Int) -> Unit,
    onBack: () -> Unit,
): Transition<T> {
    val motion = remember { SeekableTransitionState(screen) }
    val transition = rememberTransition(motion)
    val current by rememberUpdatedState(screen)
    var releaseSpeed by remember { mutableStateOf(0f) }
    LaunchedEffect(screen) {
        val speed = releaseSpeed
        releaseSpeed = 0f
        motion.animateTo(screen, if (motion.targetState == screen && motion.currentState != screen) {
            releaseSpring(speed, 1f - motion.fraction)
        } else null)
        onEdge(1)
    }
    BackGesture(
        enabled = enabled,
        preview = { event ->
            if (current == screen) {
                onEdge(if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1)
                motion.seekTo(event.progress * PreviewFraction, parent)
            }
        },
        cancel = {
            if (current == screen) {
                motion.animateTo(screen, releaseSpring(0f))
                onEdge(1)
            }
        },
        commit = { speed ->
            if (current == screen) {
                releaseSpeed = speed
                onBack()
            }
        },
    )
    return transition
}

@Composable
internal fun PagerBackHandler(pager: PagerState, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    BackGesture(
        enabled = enabled && pager.currentPage == 1,
        // Stay on the list side of the midpoint until the system commits the gesture.
        preview = { pager.scrollToPage(1, -it.progress * PreviewFraction) },
        cancel = { pager.animateScrollToPage(1, animationSpec = releaseSpring(0f)) },
        commit = { speed ->
            scope.launch {
                pager.animateScrollToPage(0, animationSpec = releaseSpring(speed, 1f + pager.currentPageOffsetFraction))
            }
        },
    )
}
