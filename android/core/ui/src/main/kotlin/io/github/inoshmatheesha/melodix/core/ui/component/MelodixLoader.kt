package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.PI
import kotlin.math.cos

/**
 * The Melodix loader, from the Windows app: the logo's four side bars bounce like an
 * equaliser while the M gently breathes. The desktop version also draws the M and
 * sweeps a light across it; at button size that is too busy, so this keeps the part
 * that reads small. Shown only while something loads; still with reduce motion.
 *
 * Its width sets its size (the logo is about twice as wide as it is tall).
 */
@Composable
fun MelodixLoader(color: Color, modifier: Modifier = Modifier, description: String = "Loading") {
    val reduced = MelodixTheme.motion.reduced
    val transition = rememberInfiniteTransition(label = "melodixLoader")
    // One clock for the bars (a full up-and-down) and one for the M's breathing.
    val bars: State<Float> = if (reduced) remember { mutableFloat(0.5f) } else transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BAR_CYCLE_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "bars",
    )
    val breath: State<Float> = if (reduced) remember { mutableFloat(0.25f) } else transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BREATH_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "breath",
    )
    val m = remember { logoM() }
    Canvas(
        modifier = modifier
            .aspectRatio(VIEW_W / VIEW_H)
            .semantics { contentDescription = description },
    ) {
        // Read only here, while drawing: the animation never recomposes anything.
        val phase = bars.value
        val mAlpha = M_LOW + (1f - M_LOW) * (0.5f - 0.5f * cos(2f * PI.toFloat() * breath.value))
        val scale = minOf(size.width / VIEW_W, size.height / VIEW_H)
        withTransform({
            translate((size.width - VIEW_W * scale) / 2f, (size.height - VIEW_H * scale) / 2f)
            scale(scale, scale, pivot = Offset.Zero)
            translate(-VIEW_X, -VIEW_Y)
        }) {
            BARS.forEach { bar -> drawBar(bar, barHeight(phase + bar.offset), color) }
            drawPath(m, color.copy(alpha = color.alpha * mAlpha))
        }
    }
}

/** A side bar of the logo, in the logo's own units, and how far ahead its bounce is. */
private class Bar(val x: Float, val y: Float, val height: Float, val offset: Float)

/** How tall a bar is (0.32 to 1 of its size) at a point of its up-and-down cycle. */
private fun barHeight(phase: Float): Float {
    val p = phase - phase.toInt()
    // Up for the first half, down for the second, eased at both ends.
    val t = if (p < 0.5f) p * 2f else 2f - p * 2f
    return BAR_LOW + (1f - BAR_LOW) * BarEase.transform(t)
}

private fun DrawScope.drawBar(bar: Bar, fraction: Float, color: Color) {
    val h = bar.height * fraction
    val top = bar.y + (bar.height - h) / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(bar.x, top),
        size = Size(BAR_W, h),
        cornerRadius = CornerRadius(BAR_W / 2f),
    )
}

/** The M of the logo (the same outline as the app icon and the desktop loader). */
private fun logoM() = Path().apply {
    val points = listOf(
        127f to 350f, 127f to 168f, 173f to 168f, 256f to 228f, 339f to 168f, 385f to 168f,
        385f to 350f, 339f to 350f, 339f to 250f, 256f to 310f, 173f to 250f, 173f to 350f,
    )
    moveTo(points[0].first, points[0].second)
    points.drop(1).forEach { (x, y) -> lineTo(x, y) }
    close()
}

private fun mutableFloat(value: Float): State<Float> = object : State<Float> {
    override val value = value
}

// The logo's drawing area (the desktop SVG's viewBox).
private const val VIEW_X = 40f
private const val VIEW_Y = 150f
private const val VIEW_W = 432f
private const val VIEW_H = 220f

private const val BAR_W = 22f

/** The bars: outer short ones and inner tall ones, each a little out of step (as on the desktop). */
private val BARS = listOf(
    Bar(x = 66f, y = 206f, height = 100f, offset = 0.25f),
    Bar(x = 100f, y = 171f, height = 170f, offset = 0.08f),
    Bar(x = 390f, y = 171f, height = 170f, offset = 0.33f),
    Bar(x = 424f, y = 206f, height = 100f, offset = 0.17f),
)

/** A bar at its lowest is this much of its height. */
private const val BAR_LOW = 0.32f

/** The M at its faintest. */
private const val M_LOW = 0.55f

/** One full up-and-down of a bar (0.9 s each way, like the desktop). */
private const val BAR_CYCLE_MS = 1_800

/** One breath of the M. */
private const val BREATH_MS = 2_400

private val BarEase = CubicBezierEasing(0.45f, 0f, 0.55f, 1f)
