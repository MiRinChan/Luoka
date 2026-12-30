package io.github.libreluoka.naruru.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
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
    const val overlapMs = 110f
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

internal data class BackDrag(
    val progress: Float = 0f,
    val fromRight: Boolean = false,
    val deltaY: Float = 0f,
    val velocity: Float = 0f,
)

internal data class PageFrame(
    val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f,
    val alpha: Float = 1f, val dim: Float = 0f,
) {
    fun toward(end: PageFrame, progress: Float, fade: Float = progress) = PageFrame(
        lerp(x, end.x, progress), lerp(y, end.y, progress), lerp(scale, end.scale, progress),
        lerp(alpha, end.alpha, fade), lerp(dim, end.dim, progress),
    )
}

// Keep one frame per live page. A change of direction can reuse both surfaces,
// including a partly faded page, without resetting a shared transition fraction.
internal class BackMotion<T>(
    initial: T,
    private val parentOf: (T) -> T,
    private val offset: Float,
    private val dim: Float,
) {
    var frames by mutableStateOf(mapOf(initial to PageFrame()))
        private set
    val screens by derivedStateOf { frames.keys.toList() }
    private var size = IntSize.Zero
    private var destination = initial
    private var exiting by mutableStateOf<T?>(null)
    private var gesture: BackDrag? = null
    private var origin: Map<T, PageFrame>? = null
    private var running: Job? = null
    private var tail: ((Float) -> Map<T, PageFrame>)? = null
    private var lastFrameNanos = Long.MIN_VALUE

    fun scrim() = frames.values.maxOf { it.dim }

    @Composable
    fun Pages(modifier: Modifier, content: @Composable (T) -> Unit) {
        Box(modifier) {
            for (page in screens) key(page) { content(page) }
        }
    }

    fun layer(screen: T, corners: Shape, overlay: SharedTransitionScope): Modifier {
        // Once Back is committed, the parent owns taps even while the departing
        // page is still visible. Only its drawing stays above the parent.
        val order = if (screen == exiting) with(overlay) {
            Modifier.zIndex(-1f).clearAndSetSemantics { }.renderInSharedTransitionScopeOverlay { true }
        } else Modifier
        return order.then(transform(screen, corners))
    }

    private fun transform(screen: T, corners: Shape) = Modifier.onSizeChanged { size = it }.graphicsLayer {
        val frame = frames[screen] ?: PageFrame(alpha = 0f)
        clip = frames.size > 1
        shape = corners
        translationX = frame.x
        translationY = frame.y
        scaleX = frame.scale
        scaleY = frame.scale
        alpha = frame.alpha
    }.drawWithContent {
        drawContent()
        val shade = frames[screen]?.dim ?: 0f
        if (shade > 0f) drawRect(Color.Black, alpha = shade)
    }

    fun preview(drag: BackDrag) {
        running?.cancel()
        tail = null
        val start = origin ?: frames.also { origin = it }
        gesture = drag
        val (p, fromRight, dy) = drag
        val margin = offset / 12f
        val shrink = (1f - BackTiming.minScale) * p
        val inset = size.width * shrink / 2f
        val shift = if (fromRight) 0f else inset - margin * p
        val vertical = (2f * abs(dy) / size.height.coerceAtLeast(1)).coerceAtMost(1f)
        val y = sign(dy) * vertical * (2f - vertical) * max(0f, size.height * shrink / 2f - margin)
        val parent = parentOf(destination)
        val behind = PageFrame(-max(offset, size.width * .95f * (1f - BackTiming.minScale)), scale = .95f, dim = dim)
        val base = start.getValue(destination).toward(PageFrame(), p)
        val background = (start[parent] ?: behind).toward(behind, p)
        // Preserve the existing draw order when a grandparent is still visible.
        val stack = if (parent in start) start else mapOf(parent to behind) + start
        frames = stack + mapOf(
            parent to background.copy(scale = background.scale * (1f - shrink)),
            destination to base.copy(x = base.x + shift, y = base.y + y, scale = base.scale - shrink),
        )
    }

    fun commit(speed: Float) { gesture = gesture?.copy(velocity = speed) }

    suspend fun settle(target: T, rebound: Boolean = false) = coroutineScope {
        running?.cancel()
        running = coroutineContext.job
        val previous = destination
        destination = target
        val returning = previous != target && target == parentOf(previous)
        exiting = previous.takeIf { returning }
        val release = gesture.takeIf { returning }
        var outgoing = tail
        tail = null
        gesture = null
        origin = null
        val start = when {
            target in frames -> frames
            returning -> mapOf(target to PageFrame(-offset)) + frames
            else -> frames + (target to PageFrame(offset, alpha = 0f))
        }
        frames = start
        if (start.size == 1 && start[target] == PageFrame()) return@coroutineScope
        val above = start.keys.dropWhile { it != target }.drop(1)
        val spec = if (rebound) spring<Float>(dampingRatio = 1f, stiffness = 1500f)
            else tween<Float>(BackTiming.duration, easing = LinearEasing)
        // Sample the interrupted timeline beyond its last displayed frame. Blend
        // positions (not two rendered images) with zero weight slope at both ends.
        fun sample(t: Float): Map<T, PageFrame> {
            val time = if (release != null) BackTiming.fraction(t) else t
            val move = if (rebound) t else BackTiming.emphasized(time)
            val fling = release?.let { BackTiming.flingScale(t, it.progress, it.velocity) } ?: 1f
            val enter = ((t * BackTiming.duration - 50f) / 83f).coerceIn(0f, 1f)
            // Fade out early; retain the transparent frame until the motion settles.
            val exit = if (release != null) (time * 5f).coerceAtMost(1f)
                else ((t * BackTiming.duration - 35f) / 83f).coerceIn(0f, 1f)
            val u = (t * BackTiming.duration / BackTiming.overlapMs).coerceIn(0f, 1f)
            val mix = u * u * (3f - 2f * u)
            val continued = if (u < 1f) outgoing?.invoke(t) else null
            return start.mapValues { (page, from) ->
                val next = when {
                    page == target -> from.toward(PageFrame(), move, if (rebound) move else enter)
                        .copy(dim = from.dim * (1f - time))
                    page in above -> {
                        val inset = size.width * (1f - from.scale) / 2f
                        from.toward(PageFrame(from.x + inset + offset, alpha = 0f), move, exit)
                    }
                    else -> from.toward(PageFrame(-offset, alpha = from.alpha), move)
                }.let { it.copy(scale = it.scale * fling) }
                continued?.get(page)?.toward(next, mix) ?: next
            }
        }
        val clock = AnimationState(initialValue = 0f, lastFrameTimeNanos = lastFrameNanos)
        clock.animateTo(1f, animationSpec = spec, sequentialAnimation = outgoing != null) {
            val t = value
            lastFrameNanos = lastFrameTimeNanos
            if (t * BackTiming.duration >= BackTiming.overlapMs) outgoing = null
            frames = sample(t).filter { (page, frame) ->
                page == target || (returning && page == previous) || frame.alpha > 0f || outgoing != null
            }
            if (!rebound) tail = { delta -> sample((t + delta).coerceAtMost(1f)) }
        }
        tail = null
        exiting = null
        frames = mapOf(target to PageFrame())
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
    val dark = isSystemInDarkTheme()
    val offset = with(LocalDensity.current) { 96.dp.toPx() }
    val layers = remember(offset, dark) {
        BackMotion(screen, parentOf, offset, if (dark) .8f else .2f)
    }
    val current by rememberUpdatedState(screen)
    LaunchedEffect(layers, screen) { layers.settle(screen) }
    BackGesture(
        enabled = enabled,
        preview = { drag ->
            if (current == screen) layers.preview(drag)
        },
        cancel = {
            if (current == screen) layers.settle(screen, rebound = true)
        },
        commit = { speed ->
            if (current == screen) {
                layers.commit(speed)
                onBack()
            }
        },
    )
    return layers
}

@Composable
internal fun PagerBackHandler(motion: HomePagerMotion, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val pager = motion.pager
    BackGesture(
        enabled = enabled && (motion.previewStart != null || pager.targetPage == 1 ||
            pager.currentPage == 1 || motion.position > 0f),
        preview = {
            val from = motion.previewStart ?: motion.position.also {
                motion.takeOver()
                motion.previewStart = it
            }
            val position = from * (1f - it.progress * .35f)
            val page = if (position >= .5f) 1 else 0
            pager.scrollToPage(page, position - page)
        },
        cancel = {
            motion.previewStart = null
            motion.settle(1, stiffness = 1500f)
        },
        commit = { speed ->
            motion.previewStart = null
            scope.launch {
                motion.settle(0, stiffness = 380f + 95f * speed.coerceIn(0f, 8f))
            }
        },
    )
}
