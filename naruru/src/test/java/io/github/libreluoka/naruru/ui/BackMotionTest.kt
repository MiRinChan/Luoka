package io.github.libreluoka.naruru.ui

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackMotionTest {
    private val clock = BroadcastFrameClock()
    private val motion = BackMotion(0, { it - 1 }, 96f, .2f)

    private suspend fun frame(ms: Long) {
        clock.sendFrame(ms * 1_000_000)
        yield()
    }

    @Test
    fun reverseDuringEntryAndReopenDuringExit() = runBlocking(clock) {
        val opening = launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(1) }
        frame(0)
        frame(100)
        val partial = motion.frames
        assertTrue(partial.getValue(1).alpha in 0.1f..0.9f)
        val closing = launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(0) }
        assertEquals(partial, motion.frames)
        frame(116)
        val continued = motion.frames.getValue(1)
        assertTrue(continued.x < partial.getValue(1).x)
        assertTrue(continued.alpha > partial.getValue(1).alpha)
        frame(177)
        val fading = motion.frames
        assertTrue(fading.getValue(1).x > continued.x)
        assertTrue(fading.getValue(1).alpha < partial.getValue(1).alpha)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(1) }
        assertEquals(fading, motion.frames)
        frame(193)
        assertTrue(motion.frames.getValue(1).x > fading.getValue(1).x)
        frame(700)
        assertTrue(opening.isCancelled && closing.isCancelled)
        assertEquals(mapOf(1 to PageFrame()), motion.frames)
    }

    @Test
    fun reopenHalfwayThroughCommittedPredictiveBack() = runBlocking(clock) {
        motion.preview(BackDrag(.72f, deltaY = 60f))
        motion.commit(2f)
        val exit = launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(-1) }
        frame(0)
        frame(90)
        assertEquals(.52254f, motion.frames.getValue(0).alpha, .001f)
        frame(133)
        assertEquals(0f, motion.frames.getValue(0).alpha, .001f)
        frame(225)
        val halfway = motion.frames
        val leaving = halfway.getValue(0)
        assertEquals(0f, leaving.alpha, .001f)
        assertTrue(leaving.scale < 1f)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(0) }
        assertEquals(halfway, motion.frames)
        frame(241)
        assertEquals(0f, motion.frames.getValue(0).alpha, .001f)
        frame(335)
        val entering = motion.frames.getValue(0)
        assertTrue(entering.x < leaving.x)
        assertTrue(entering.alpha > leaving.alpha)
        assertTrue(entering.scale > leaving.scale)
        frame(700)
        assertTrue(exit.isCancelled)
        assertEquals(mapOf(0 to PageFrame()), motion.frames)
    }

    @Test
    fun consecutiveBackGesturesKeepTheParentAboveTheGrandparent() = runBlocking(clock) {
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(1) }
        frame(0)
        frame(150)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(2) }
        frame(151)
        frame(301)
        motion.preview(BackDrag(.5f))
        assertEquals(listOf(0, 1, 2), motion.screens)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(1) }
        frame(302)
        frame(350)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(0) }
        frame(351)
        frame(900)
        assertEquals(mapOf(0 to PageFrame()), motion.frames)
    }

    @Test
    fun newDragTakesOverReboundAtItsCurrentPosition() = runBlocking(clock) {
        motion.preview(BackDrag(.7f))
        val rebound = launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(0, rebound = true) }
        frame(0)
        frame(32)
        val partial = motion.frames
        motion.preview(BackDrag())
        assertEquals(partial, motion.frames)
        motion.preview(BackDrag(.4f))
        motion.commit(1f)
        launch(start = CoroutineStart.UNDISPATCHED) { motion.settle(-1) }
        frame(33)
        frame(600)
        assertTrue(rebound.isCancelled)
        assertEquals(mapOf(-1 to PageFrame()), motion.frames)
    }
}
