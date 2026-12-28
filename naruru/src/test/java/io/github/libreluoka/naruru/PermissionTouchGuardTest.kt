package io.github.libreluoka.naruru

import android.view.MotionEvent
import io.github.libreluoka.naruru.PermissionTouchGuard.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionTouchGuardTest {
    @Test
    fun obscuredDownCannotBecomeAnUnobscuredClick() {
        val guard = PermissionTouchGuard()
        assertEquals(Result.Block, guard.check(MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertEquals(Result.Ignore, guard.check(MotionEvent.ACTION_UP, 0))
        assertEquals(Result.Pass, guard.check(MotionEvent.ACTION_DOWN, 0))
        assertEquals(Result.Pass, guard.check(MotionEvent.ACTION_UP, 0))
    }

    @Test
    fun partialCoverageCancelsAnActiveGestureIncludingItsRelease() {
        val guard = PermissionTouchGuard()
        val partial = MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        assertEquals(Result.Pass, guard.check(MotionEvent.ACTION_DOWN, 0))
        assertEquals(Result.Block, guard.check(MotionEvent.ACTION_MOVE, partial))
        assertEquals(Result.Ignore, guard.check(MotionEvent.ACTION_POINTER_UP, 0))
        assertEquals(Result.Ignore, guard.check(MotionEvent.ACTION_UP, 0))
        assertEquals(Result.Pass, guard.check(MotionEvent.ACTION_DOWN, 0))
        assertEquals(Result.Block, guard.check(MotionEvent.ACTION_UP, partial))
    }
}
