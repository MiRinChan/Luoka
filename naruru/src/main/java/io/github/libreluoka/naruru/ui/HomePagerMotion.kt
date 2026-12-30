package io.github.libreluoka.naruru.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

internal fun homePagerPosition(currentPage: Int, offsetFraction: Float) =
    (currentPage + offsetFraction).coerceIn(0f, 1f)

internal class HomePagerMotion(val pager: PagerState) {
    val position get() = homePagerPosition(pager.currentPage, pager.currentPageOffsetFraction)
    var previewStart by mutableStateOf<Float?>(null)
    var touching by mutableStateOf(false)
    private var animation: Job? = null
    private var velocity = 0f

    fun takeOver() {
        animation?.cancel()
        velocity = 0f
    }

    // Keep velocity in pages/second so a reversal also works after an inset change.
    suspend fun settle(page: Int, stiffness: Float = 380f) = coroutineScope {
        val initialVelocity = velocity
        animation?.cancel()
        val owner = coroutineContext.job
        animation = owner
        try {
            pager.scroll {
                with(pager) { updateTargetPage(page) }
                val clock = AnimationState(position, initialVelocity)
                clock.animateTo(page.toFloat(), spring(.92f, stiffness, .0005f)) {
                    this@HomePagerMotion.velocity = this.velocity
                    val layout = pager.layoutInfo
                    scrollBy((value.coerceIn(0f, 1f) - position) * (layout.pageSize + layout.pageSpacing))
                }
                // A spring can finish within tolerance while a pixel of the next page remains.
                with(pager) { updateCurrentPage(page, 0f) }
            }
        } finally {
            if (animation === owner) {
                animation = null
                velocity = 0f
            }
        }
    }
}

@Composable
internal fun Modifier.homePagerEdges(
    motion: HomePagerMotion, top: Dp, bottom: Dp, surface: Color, bar: Color,
): Modifier {
    val pager = motion.pager
    // A cancelled drag or a child consuming the fling may leave no snap callback.
    LaunchedEffect(motion) {
        fun stranded() = !motion.touching && motion.previewStart == null && !pager.isScrollInProgress &&
            pager.currentPageOffsetFraction != 0f
        snapshotFlow { stranded() }.collect { idle ->
            if (idle) launch {
                withFrameNanos { }
                if (stranded()) motion.settle(pager.currentPage)
            }
        }
    }
    var dock by remember(motion) { mutableIntStateOf(pager.currentPage) }
    LaunchedEffect(motion) {
        snapshotFlow { !pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f }
            .collect { settled -> if (settled) dock = pager.currentPage }
    }
    val upper by animateFloatAsState(if (dock == 1) 1f else 0f, tween(if (dock == 1) 240 else 100), label = "status-fill")
    val lower by animateFloatAsState(if (dock == 0) 1f else 0f, tween(if (dock == 0) 240 else 100), label = "navigation-fill")
    val wave = remember { Path() }
    return pointerInput(motion) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            motion.touching = true
            try {
                while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit
            } finally {
                motion.touching = false
            }
        }
    }.drawWithContent {
        drawContent()
        drawDock(top.roundToPx().toFloat(), upper, true, surface, bar, wave)
        drawDock(bottom.roundToPx().toFloat(), lower, false, surface, bar, wave)
    }
}

private fun DrawScope.drawDock(height: Float, fill: Float, top: Boolean, surface: Color, bar: Color, wave: Path) {
    if (height <= 0f) return
    val origin = if (top) height else size.height - height
    val span = if (top) -height else height
    drawRect(if (fill == 1f) bar else surface, Offset(0f, if (top) 0f else origin), Size(size.width, height))
    if (fill <= 0f || fill >= 1f) return
    // A shallow, centre-leading wave grows from the header seam to the screen edge.
    val bend = .85f * fill * (1f - fill)
    val edge = origin + span * (fill - bend)
    wave.reset()
    wave.moveTo(0f, origin)
    wave.lineTo(0f, edge)
    wave.quadraticTo(size.width / 2f, origin + span * (fill + bend), size.width, edge)
    wave.lineTo(size.width, origin)
    wave.close()
    drawPath(wave, bar)
}
