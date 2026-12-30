package io.github.libreluoka.naruru.ui.theme

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.hypot

class SmoothCornerShapeTest {
    @Test
    fun transitionMeetsCircleWithMatchingTangentAndCurvature() {
        // Evaluate the first and second derivatives at the end of the unit cubic.
        val dx = 3f * (0.5f - TANGENT)
        val dy = 3f * (1f - COS_30)
        val ddx = 6f * (0.5f - 2f * TANGENT + FIRST_CONTROL)
        val ddy = 6f * (1f - COS_30)
        val speed = hypot(dx, dy)
        assertEquals(0f, dx * 0.5f - dy * COS_30, 1e-6f)
        assertEquals(1f, (dx * ddy - dy * ddx) / (speed * speed * speed), 1e-5f)
    }

    @Test
    fun pageCornersRespectThePhysicalDisplayAndTheMinimum() {
        val size = Size(500f, 800f)
        val density = Density(2f)
        val screen = NaruruCorners(0.dp, 24.dp, 56.dp, 42.dp)
        val page = screen.page
        assertEquals(64f, page.topStart.toPx(size, density), 0.001f)
        assertEquals(64f, page.topEnd.toPx(size, density), 0.001f)
        assertEquals(112f, page.bottomEnd.toPx(size, density), 0.001f)
        assertEquals(84f, page.bottomStart.toPx(size, density), 0.001f)
        assertEquals(112f, screen.copy(direction = LayoutDirection.Rtl).page.bottomStart.toPx(size, density), 0.001f)
        assertEquals(80f, screen.card.topStart.toPx(size, density), 0.001f)
        assertEquals(12f, screen.settingsGroup(true, false).bottomStart.toPx(size, density), 0.001f)
        assertEquals(40.dp, screen.promptInset + 16.dp)
        assertEquals(40.dp, screen.settingsSwitchInset + 16.dp)
    }

    @Test
    fun edgeClearanceAccountsForTheLargerCornerOnEachEdge() {
        val screen = NaruruCorners(0.dp, 24.dp, 56.dp, 42.dp)
        assertEquals(13.dp, screen.safeTop)
        assertEquals(29.dp, screen.safeBottom)
        assertEquals(screen.safeBottom, screen.copy(bottomRight = 42.dp, bottomLeft = 56.dp).safeBottom)
        val distance = hypot(56f - 12f, 56f - screen.safeBottom.value)
        org.junit.Assert.assertTrue(distance <= 56f - 4f)
    }

    @Test
    fun actionAndContainerArcsHaveTheSameCenter() {
        val corners = NaruruCorners()
        val size = Size(200f, 100f)
        for (scale in listOf(1f, 2f, 2.625f)) {
            val density = Density(scale)
            val inner = NaruruCorners.action.topEnd.toPx(size, density)
            val iconCenter = corners.promptIconInset + NaruruCorners.promptIconSize / 2
            val promptRadius = corners.prompt.topStart.toPx(size, density)
            assertEquals(iconCenter.value * scale, promptRadius, 0.001f)
            assertEquals(inner + corners.promptInset.value * scale, promptRadius, 0.001f)
            val first = corners.group(first = true, last = false)
            assertEquals(inner + 10f * scale, first.topEnd.toPx(size, density), 0.001f)
            assertEquals(6f * scale, first.bottomEnd.toPx(size, density), 0.001f)
            val settingsFirst = corners.settingsGroup(first = true, last = false)
            val switchCenter = NaruruCorners.switchRadius + corners.settingsSwitchInset
            val badgeCenter = NaruruCorners.settingsBadgeSize / 2 + corners.settingsBadgeInset
            assertEquals(switchCenter.value * scale, settingsFirst.topEnd.toPx(size, density), 0.001f)
            assertEquals(badgeCenter.value * scale, settingsFirst.topStart.toPx(size, density), 0.001f)
            assertEquals(6f * scale, settingsFirst.bottomEnd.toPx(size, density), 0.001f)
            assertEquals(
                (NaruruCorners.switchRadius * 2 + corners.settingsSwitchInset * 2).value,
                corners.settingsRowMinHeight.value,
                0.001f,
            )
            for (gap in listOf(16.dp, 20.dp)) {
                val outer = corners.aroundAction(gap).bottomEnd.toPx(size, density)
                assertEquals(inner + gap.value * scale, outer, 0.001f)
            }
        }
    }
}
