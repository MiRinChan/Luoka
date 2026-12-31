package io.github.libreluoka.naruru.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

// The header travels between the two system bars; the dock fills the remaining inset.
internal fun homePagerSpacing(header: Dp, top: Dp, bottom: Dp) = -(header + top + bottom)

internal fun homePagerPosition(currentPage: Int, offsetFraction: Float) =
    (currentPage + offsetFraction).coerceIn(0f, 1f)

// Anchor both ends to the moving header so even the first pixel pulls the wave back.
internal fun homeDockReach(inset: Float, gap: Int, travel: Int): Float {
    val distance = (gap / (.2f * travel)).coerceIn(0f, 1f)
    return inset * (1f - distance * distance)
}

internal class HomePagerMotion(val pager: PagerState) {
    val position get() = homePagerPosition(pager.currentPage, pager.currentPageOffsetFraction)
    val appsOffset get() = pager.layoutInfo.visiblePagesInfo.firstOrNull { it.index == 1 }?.offset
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
        // The Apps page offset is also the distance from the header to its upper dock.
        val layout = pager.layoutInfo
        val travel = (layout.pageSize + layout.pageSpacing).coerceAtLeast(1)
        val upperGap = motion.appsOffset?.coerceIn(0, travel) ?: travel
        drawDock(top.roundToPx(), upperGap, travel, true, surface, bar, wave)
        drawDock(bottom.roundToPx(), travel - upperGap, travel, false, surface, bar, wave)
    }
}

private fun DrawScope.drawDock(
    inset: Int, gap: Int, travel: Int, top: Boolean, surface: Color, bar: Color, wave: Path,
) {
    if (inset <= 0) return
    val height = inset.toFloat()
    // Let the blurred list show through the navigation area until the header docks.
    if (top || gap == 0) {
        drawRect(if (gap == 0) bar else surface, Offset(0f, if (top) 0f else size.height - height), Size(size.width, height))
    }
    val reach = homeDockReach(height, gap, travel)
    if (reach <= 0f || gap == 0) return
    val origin = if (top) height + gap else size.height - height - gap
    val span = if (top) -height else height
    val fill = reach / height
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
