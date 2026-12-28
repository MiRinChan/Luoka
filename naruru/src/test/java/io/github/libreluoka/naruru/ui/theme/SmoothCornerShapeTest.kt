package io.github.libreluoka.naruru.ui.theme

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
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
    fun actionAndContainerArcsHaveTheSameCenter() {
        val size = Size(200f, 100f)
        for (scale in listOf(1f, 2f, 2.625f)) {
            val density = Density(scale)
            val inner = NaruruCorners.action.topEnd.toPx(size, density)
            val iconCenter = NaruruCorners.promptIconInset + NaruruCorners.promptIconSize / 2
            val promptRadius = NaruruCorners.prompt.topStart.toPx(size, density)
            assertEquals(iconCenter.value * scale, promptRadius, 0.001f)
            assertEquals(inner + NaruruCorners.promptInset.value * scale, promptRadius, 0.001f)
            val first = NaruruCorners.group(first = true, last = false)
            assertEquals(inner + 10f * scale, first.topEnd.toPx(size, density), 0.001f)
            assertEquals(6f * scale, first.bottomEnd.toPx(size, density), 0.001f)
            val settingsFirst = NaruruCorners.settingsGroup(first = true, last = false)
            val switchCenter = NaruruCorners.switchRadius + NaruruCorners.settingsSwitchInset
            val badgeCenter = NaruruCorners.settingsBadgeSize / 2 + NaruruCorners.settingsBadgeInset
            assertEquals(switchCenter.value * scale, settingsFirst.topEnd.toPx(size, density), 0.001f)
            assertEquals(badgeCenter.value * scale, settingsFirst.topStart.toPx(size, density), 0.001f)
            assertEquals(6f * scale, settingsFirst.bottomEnd.toPx(size, density), 0.001f)
            assertEquals(
                (NaruruCorners.switchRadius * 2 + NaruruCorners.settingsSwitchInset * 2).value,
                NaruruCorners.settingsRowMinHeight.value,
                0.001f,
            )
            for (gap in listOf(16.dp, 20.dp)) {
                val outer = NaruruCorners.aroundAction(gap).bottomEnd.toPx(size, density)
                assertEquals(inner + gap.value * scale, outer, 0.001f)
            }
        }
    }
}
