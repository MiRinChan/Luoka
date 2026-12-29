package io.github.libreluoka.naruru.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// GeminiHelper chat footer geometry, restricted to the visible strip.
// Each axis uses a normalized 13-tap Gaussian (sigma = 2.56 samples).
private const val FooterPass = """
uniform shader source;
uniform float2 bounds;
uniform float2 stride;

half4 pairAt(float2 p, float2 delta) {
    float2 lo = float2(0.5);
    float2 hi = bounds - lo;
    return source.eval(clamp(p - delta, lo, hi)) + source.eval(clamp(p + delta, lo, hi));
}

half4 main(float2 p) {
    float progress = p.y / bounds.y;
    float2 stepVec = stride * (progress * progress);
    half4 center = source.eval(p);
    if (max(stepVec.x, stepVec.y) < 0.15) return center;
    return center * 0.157508
        + pairAt(p, stepVec)       * 0.145938
        + pairAt(p, stepVec * 2.0) * 0.116082
        + pairAt(p, stepVec * 3.0) * 0.079268
        + pairAt(p, stepVec * 4.0) * 0.046468
        + pairAt(p, stepVec * 5.0) * 0.023386
        + pairAt(p, stepVec * 6.0) * 0.010104;
}
"""

@RequiresApi(33)
private class BottomBlurApi33 {
    private val horizontal = RuntimeShader(FooterPass)
    private val vertical = RuntimeShader(FooterPass)

    fun createEffect(width: Float, height: Float, step: Float): ComposeRenderEffect {
        fun pass(shader: RuntimeShader, dx: Float, dy: Float): RenderEffect {
            shader.setFloatUniform("bounds", width.coerceAtLeast(1f), height)
            shader.setFloatUniform("stride", dx, dy)
            return RenderEffect.createRuntimeShaderEffect(shader, "source")
        }
        return RenderEffect.createChainEffect(
            pass(vertical, 0f, step),
            pass(horizontal, step, 0f),
        ).asComposeRenderEffect()
    }
}

@Composable
internal fun Modifier.bottomBlur(height: Dp, background: Color, enabled: () -> Boolean): Modifier {
    if (Build.VERSION.SDK_INT < 33) {
        return drawWithCache {
            val h = height.toPx().roundToInt().coerceIn(1, size.height.toInt().coerceAtLeast(1))
            val y = size.height - h
            val fade = Brush.verticalGradient(
                0f to background.copy(alpha = 0f),
                .25f to background.copy(alpha = .28f),
                .5f to background.copy(alpha = .68f),
                .75f to background.copy(alpha = .90f),
                1f to background,
                startY = y, endY = size.height,
            )
            onDrawWithContent {
                drawContent()
                if (enabled() && size.width >= 1f && size.height >= 1f) {
                    drawRect(fade, topLeft = Offset(0f, y), size = Size(size.width, h.toFloat()))
                }
            }
        }
    }
    return bottomBlurApi33(height, background, enabled)
}

@RequiresApi(33)
@Composable
private fun Modifier.bottomBlurApi33(height: Dp, background: Color, enabled: () -> Boolean): Modifier {
    val content = rememberGraphicsLayer()
    val strip = rememberGraphicsLayer()
    val blur = remember { BottomBlurApi33() }
    return drawWithCache {
        val h = height.toPx().roundToInt().coerceIn(1, size.height.toInt().coerceAtLeast(1))
        val y = size.height - h
        val step = 10.5.dp.toPx() / 6f
        strip.renderEffect = blur.createEffect(size.width, h.toFloat(), step)
        val fade = Brush.verticalGradient(
            0f to background.copy(alpha = 0f),
            .25f to background.copy(alpha = .216f),
            .5f to background.copy(alpha = .588f),
            .75f to background.copy(alpha = .863f),
            1f to background,
            startY = y, endY = size.height,
        )
        onDrawWithContent {
            if (!enabled() || size.width < 1f || size.height < 1f) {
                drawContent()
            } else {
                content.record { this@onDrawWithContent.drawContent() }
                clipRect(bottom = y) { drawLayer(content) }
                strip.record(size = IntSize(size.width.toInt(), h)) {
                    translate(top = -y) { drawLayer(content) }
                }
                clipRect(top = y) { translate(top = y) { drawLayer(strip) } }
                drawRect(fade, topLeft = Offset(0f, y), size = Size(size.width, h.toFloat()))
            }
        }
    }
}
