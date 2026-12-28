package io.github.libreluoka.naruru.ui.theme

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/** A circular core with curvature-continuous transitions to the straight edges. */
@Immutable
class SmoothCornerShape private constructor(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {
    constructor(topStart: Dp, topEnd: Dp, bottomEnd: Dp, bottomStart: Dp) :
        this(CornerSize(topStart), CornerSize(topEnd), CornerSize(bottomEnd), CornerSize(bottomStart))

    constructor(radius: Dp) : this(radius, radius, radius, radius)

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ) = SmoothCornerShape(topStart, topEnd, bottomEnd, bottomStart)

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        val (w, h) = size
        val limit = size.minDimension / 2f
        val ltr = layoutDirection == LayoutDirection.Ltr
        val tl = minOf(limit, if (ltr) topStart else topEnd)
        val tr = minOf(limit, if (ltr) topEnd else topStart)
        val br = minOf(limit, if (ltr) bottomEnd else bottomStart)
        val bl = minOf(limit, if (ltr) bottomStart else bottomEnd)
        return Outline.Generic(Path().apply {
            moveTo(w / 2f, 0f)
            corner(w - tr, tr, tr, limit, 1f, 0f, -60f)
            corner(w - br, h - br, br, limit, 0f, 1f, 30f)
            corner(bl, h - bl, bl, limit, -1f, 0f, 120f)
            corner(tl, tl, tl, limit, 0f, -1f, 210f)
            close()
        })
    }
}

// In unit-radius coordinates the tangent at 30° intersects the edge at tan(15°).
// Collinear controls give zero initial curvature. The second spacing gives 1/r at the arc.
internal const val TANGENT = 0.2679492f
internal const val FIRST_CONTROL = TANGENT - 3f * TANGENT * TANGENT
internal const val COS_30 = 0.8660254f

private fun Path.corner(
    cx: Float, cy: Float, r: Float, limit: Float, dx: Float, dy: Float, angle: Float,
) {
    // Rotate the same local corner through four quarter turns.
    fun x(u: Float, v: Float) = cx + dx * u - dy * v
    fun y(u: Float, v: Float) = cy + dy * u + dx * v
    val extension = minOf(0.28f * r, limit - r)
    lineTo(x(-extension, -r), y(-extension, -r))
    if (r == 0f) return
    val a = FIRST_CONTROL * r
    val b = TANGENT * r
    val c = COS_30 * r
    cubicTo(x(a, -r), y(a, -r), x(b, -r), y(b, -r), x(r / 2, -c), y(r / 2, -c))
    arcTo(Rect(cx - r, cy - r, cx + r, cy + r), angle, 30f, false)
    cubicTo(x(r, -b), y(r, -b), x(r, -a), y(r, -a), x(r, extension), y(r, extension))
}
