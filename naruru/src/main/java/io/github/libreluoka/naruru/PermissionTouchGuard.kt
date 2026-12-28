package io.github.libreluoka.naruru

import android.view.MotionEvent

/** Reject the entire gesture even if the covering window disappears before UP. */
internal class PermissionTouchGuard {
    enum class Result { Pass, Block, Ignore }

    private var blocked = false

    fun check(action: Int, flags: Int): Result {
        if (action == MotionEvent.ACTION_DOWN) blocked = false
        if (blocked) return Result.Ignore
        val obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        if (flags and obscured == 0) return Result.Pass
        blocked = true
        return Result.Block
    }
}
