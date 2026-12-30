package io.github.libreluoka.naruru.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sign

internal fun backDestination(screen: ManagerScreen): NavRoute = when (screen) {
    NavRoute.StartupDetails, NavRoute.AdbTcpDetails -> NavRoute.Settings
    else -> NavRoute.Home
}

// Motion parameters from AOSP android17-qpr2-release, WM Shell's
// DefaultCrossActivityBackAnimation and CrossActivityBackAnimation.
// BackEventCompat already carries Android's spring-smoothed progress.
internal object BackTiming {
    const val duration = 450
    const val minScale = .85f
    val gesture = CubicBezierEasing(.1f, .1f, 0f, 1f)
    private val fling = FloatSpringSpec(dampingRatio = .75f, stiffness = 200f)

    // Normalize the two segments of Interpolators.EMPHASIZED at their shared knot.
    private const val knot = .166666f
    private val first = CubicBezierEasing(.05f / knot, 0f, .133333f / knot, .06f / .4f)
    private val second = CubicBezierEasing(
        (.208333f - knot) / (1f - knot), .7f, (.25f - knot) / (1f - knot), 1f,
    )

    fun emphasized(t: Float) = if (t < knot) .4f * first.transform(t / knot)
        else .4f + .6f * second.transform((t - knot) / (1f - knot))

    // ValueAnimator applies AccelerateDecelerateInterpolator before animatedFraction.
    fun fraction(t: Float) = ((1.0 - cos(PI * t)) * .5).toFloat()

    fun flingScale(t: Float, progress: Float, velocity: Float): Float {
        if (t <= 0f || t >= 1f) return 1f
        val speed = (velocity * (1f - minScale) * 2f)
            .coerceIn(if (progress < .1f) 1.2f else 0f, 10f)
        return fling.getValueFromNanos((t * duration * 1_000_000).toLong(), 1f, 1f, -speed)
            .coerceAtMost(1f)
    }
}

// Framework activity_open_enter.xml and activity_open_exit.xml.
internal fun pageEnter(distance: Int) =
    slideInHorizontally(tween(BackTiming.duration, easing = Easing(BackTiming::emphasized))) { distance } +
        fadeIn(tween(83, delayMillis = 50, easing = LinearEasing))

internal data class BackDrag(
    val progress: Float = 0f,
    val fromRight: Boolean = false,
    val deltaY: Float = 0f,
    val velocity: Float = 0f,
)

internal class BackMotion<T>(
    val transition: Transition<T>,
    private val motion: SeekableTransitionState<T>,
    private val parentOf: (T) -> T,
    private val dim: Float,
) {
    var drag by mutableStateOf<BackDrag?>(null)
    private val returning: Boolean
        get() = motion.currentState != motion.targetState && parentOf(motion.currentState) == motion.targetState

    fun scrim(): Float = if (returning && drag != null) dim * (1f - BackTiming.fraction(motion.fraction)) else 0f

    fun exit() = fadeOut(tween(BackTiming.duration, easing = { t ->
        if (drag == null) ((t * BackTiming.duration - 35f) / 83f).coerceIn(0f, 1f)
        else (BackTiming.fraction(t) * 5f).coerceAtMost(1f)
    }))

    fun layer(screen: T, corners: Shape): Modifier = Modifier.graphicsLayer {
        clip = motion.currentState != motion.targetState
        shape = corners
        val parent = screen == motion.targetState
        val t = motion.fraction
        val offset = 96.dp.toPx()
        val gesture = drag
        if (!returning || gesture == null) {
            // Keep the previous surface opaque as it recedes. A button or key
            // closes a page with the reversed slide, without a gesture preview.
            val progress = BackTiming.emphasized(t)
            scaleX = 1f
            scaleY = 1f
            translationY = 0f
            translationX = when {
                motion.currentState == motion.targetState -> 0f
                returning -> offset * (progress - if (parent) 1f else 0f)
                !parent -> -offset * progress
                else -> 0f
            }
            return@graphicsLayer
        }
        val (p, fromRight, dy, speed) = gesture
        val settle = BackTiming.emphasized(BackTiming.fraction(t))
        val margin = 8.dp.toPx()
        val shrink = (1f - BackTiming.minScale) * p
        val inset = size.width * shrink / 2f
        val shift = if (fromRight) 0f else inset - margin * p
        val startX = if (parent) -max(offset, size.width * .95f * (1f - BackTiming.minScale)) else shift
        val endX = if (parent) 0f else shift + inset + offset
        val startScale = (if (parent) .95f else 1f) * (1f - shrink)
        val scale = startScale + (1f - startScale) * settle
        scaleX = scale * BackTiming.flingScale(t, p, speed)
        scaleY = scaleX
        translationX = startX + (endX - startX) * settle
        val vertical = (2f * abs(dy) / size.height.coerceAtLeast(1f)).coerceAtMost(1f)
        translationY = sign(dy) * vertical * (2f - vertical) *
            max(0f, size.height * shrink / 2f - margin) * (1f - settle)
    }.drawWithContent {
        drawContent()
        if (screen == motion.targetState && returning) drawRect(Color.Black, alpha = scrim())
    }
}

@Composable
private fun BackGesture(
    enabled: Boolean,
    preview: suspend (BackDrag) -> Unit,
    cancel: suspend () -> Unit,
    commit: (Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var rebound by remember { mutableStateOf<Job?>(null) }
    PredictiveBackHandler(enabled) { events ->
        rebound?.cancel()
        val tracker = VelocityTracker.obtain()
        var initialY: Float? = null
        var down: Long? = null
        try {
            events.collect { event ->
                val startY = initialY ?: event.touchY.also { initialY = it }
                val progress = BackTiming.gesture.transform(event.progress)
                // AndroidX reports zero when the platform lacks frame timestamps (API 34–35).
                val time = event.frameTimeMillis.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                val start = down ?: time.also { down = it }
                val sample = MotionEvent.obtain(start, time, MotionEvent.ACTION_MOVE, progress, 0f, 0)
                tracker.addMovement(sample)
                sample.recycle()
                preview(BackDrag(progress, event.swipeEdge == BackEventCompat.EDGE_RIGHT, event.touchY - startY))
            }
            tracker.computeCurrentVelocity(1000)
            commit(tracker.xVelocity)
        } catch (cancelled: CancellationException) {
            if (initialY != null) rebound = scope.launch { cancel() }
            throw cancelled
        } finally {
            tracker.recycle()
        }
    }
}

@Composable
internal fun <T> backTransition(
    screen: T,
    parentOf: (T) -> T,
    enabled: Boolean,
    onBack: () -> Unit,
): BackMotion<T> {
    val motion = remember { SeekableTransitionState(screen) }
    val transition = rememberTransition(motion)
    val dark = isSystemInDarkTheme()
    val layers = remember(transition, dark) {
        BackMotion(transition, motion, parentOf, if (dark) .8f else .2f)
    }
    val current by rememberUpdatedState(screen)
    LaunchedEffect(screen) {
        val returning = screen != motion.currentState && screen == parentOf(motion.currentState)
        motion.animateTo(screen, if (returning) tween(BackTiming.duration, easing = LinearEasing) else null)
        layers.drag = null
    }
    BackGesture(
        enabled = enabled,
        preview = { drag ->
            if (current == screen) {
                layers.drag = drag
                // Compose the parent now, but do not start the 450 ms release clock.
                if (motion.targetState != parentOf(screen)) motion.seekTo(0f, parentOf(screen))
            }
        },
        cancel = {
            if (current == screen) {
                val last = layers.drag
                if (last != null && last.progress > 0f) {
                    animate(last.progress, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 1500f)) { p, _ ->
                        layers.drag = last.copy(progress = p)
                    }
                }
                if (current == screen) {
                    motion.snapTo(screen)
                    layers.drag = null
                }
            }
        },
        commit = { speed ->
            if (current == screen) {
                layers.drag = layers.drag?.copy(velocity = speed)
                onBack()
            }
        },
    )
    return layers
}

@Composable
internal fun PagerBackHandler(pager: PagerState, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    BackGesture(
        enabled = enabled && pager.currentPage == 1,
        preview = { pager.scrollToPage(1, -it.progress * .35f) },
        cancel = { pager.animateScrollToPage(1, animationSpec = spring(stiffness = 1500f)) },
        commit = { speed ->
            scope.launch {
                pager.animateScrollToPage(0, animationSpec = spring(
                    dampingRatio = .92f, stiffness = 380f + 95f * speed.coerceIn(0f, 8f),
                ))
            }
        },
    )
}
