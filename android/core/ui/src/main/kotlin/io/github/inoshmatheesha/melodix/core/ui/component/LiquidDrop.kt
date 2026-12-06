package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The shape of the "water drop": the glass highlight behind the selected tab of the
 * tab bar and of the switch tabs ([SegmentedPills]).
 *
 * Its two edges move on their own springs. Going to a new tab, the front edge springs
 * ahead and the back edge follows a moment later, so the drop stretches toward the tab,
 * gets thinner (like real water, a long drop is a thin drop), then pulls itself
 * together and settles with a small wobble.
 */
internal object LiquidDrop {

    /** How much thinner the drop gets at full stretch. */
    const val THIN = 0.2f

    /** The stretch (in tabs) at which the drop is as thin as it gets. */
    const val FULL_STRETCH = 1.5f

    /**
     * Where to draw the drop.
     *
     * @param left the back/left edge, in tabs (2f = the left side of the third tab).
     * @param right the right edge, in tabs, counted the same way (the drop covers
     *   tab [right] up to its right side).
     * @param tabPx the width of one tab in pixels.
     */
    fun shape(left: Float, right: Float, tabPx: Float): Shape {
        // The edges can cross for a moment while the drop wobbles: it is still one drop.
        val start = minOf(left, right) * tabPx
        val end = (maxOf(left, right) + 1f) * tabPx
        val stretch = (abs(right - left) / FULL_STRETCH).coerceIn(0f, 1f)
        return Shape(
            x = start,
            width = end - start,
            heightScale = 1f - THIN * stretch,
            stretch = stretch,
        )
    }

    /**
     * @param x the left side in pixels. @param width in pixels.
     * @param heightScale 1 at rest, smaller while stretched.
     * @param stretch 0 at rest to 1 at full stretch (the rim shines a little more).
     */
    data class Shape(val x: Float, val width: Float, val heightScale: Float, val stretch: Float)
}

/** The water drop's state: its two edges (in tabs, see [LiquidDrop]) and how lifted it is. */
@Stable
internal class DropEdges(start: Float) {
    val left = Animatable(start)
    val right = Animatable(start)

    /** 0 = resting in the bar, 1 = lifted and swollen (it dips a little below 0 as it lands). */
    val lift = Animatable(0f)
}

/**
 * Moves the drop to [selected]: it lifts at once, the front edge springs ahead and the
 * back edge follows on a softer spring, so the drop stretches, catches up and wobbles
 * into place as it sinks back into the bar. With reduce motion it jumps there instead.
 */
@Composable
internal fun rememberLiquidDrop(selected: Int): DropEdges {
    val edges = remember { DropEdges(selected.toFloat()) }
    val reduced = MelodixTheme.motion.reduced
    LaunchedEffect(selected, reduced) {
        val target = selected.toFloat()
        if (reduced) {
            edges.left.snapTo(target)
            edges.right.snapTo(target)
            edges.lift.snapTo(0f)
            return@LaunchedEffect
        }
        // Already there (first show): nothing to do.
        if (edges.left.value == target && edges.right.value == target) return@LaunchedEffect
        val goingRight = target > (edges.left.value + edges.right.value) / 2f
        launch { edges.right.animateTo(target, if (goingRight) DropFront else DropBack) }
        launch { edges.left.animateTo(target, if (goingRight) DropBack else DropFront) }
        launch {
            edges.lift.animateTo(1f, DropLiftUp)
            edges.lift.animateTo(0f, DropLiftDown)
        }
    }
    return edges
}

/** The front edge: quick, with a little overshoot. */
private val DropFront = spring<Float>(dampingRatio = 0.7f, stiffness = 520f)

/** The back edge: slower and softer, so the drop stretches and then wobbles as it lands. */
private val DropBack = spring<Float>(dampingRatio = 0.55f, stiffness = 200f)

/** Lifting: fast and firm. */
private val DropLiftUp = spring<Float>(dampingRatio = 0.9f, stiffness = 900f)

/** Sinking back: soft, with a little jelly bounce. */
private val DropLiftDown = spring<Float>(dampingRatio = 0.5f, stiffness = 240f)

/**
 * Draws the drop as a small piece of curved glass: a soft shadow under it (it floats),
 * a clear body, light coming in at the top left, depth at the bottom, a bright rim and
 * a shine spot. All of it gets stronger while the drop is lifted. [tint] colours the
 * glass a little (the switch tabs show the accent through it).
 */
internal fun Modifier.glassDrop(drop: DropEdges, tint: Color = Color.Transparent): Modifier = this
    .dropShadow(CircleShape) {
        val lift = drop.lift.value.coerceAtLeast(0f)
        radius = (10.dp + 10.dp * lift).toPx()
        color = Color.Black
        alpha = 0.30f + 0.20f * lift
        offset = Offset(0f, (2.dp + 3.dp * lift).toPx())
    }
    .drawBehind {
        val lift = drop.lift.value.coerceAtLeast(0f)
        val radius = CornerRadius(size.height / 2f)
        // The tint first (if any), deeper at the bottom like coloured glass...
        if (tint.alpha > 0f) {
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to tint.copy(alpha = tint.alpha * 0.7f),
                    1f to tint,
                ),
                cornerRadius = radius,
            )
        }
        // ...then the body: clear glass, a little lighter at the top.
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.17f + 0.05f * lift),
                1f to Color.White.copy(alpha = 0.06f + 0.03f * lift),
            ),
            cornerRadius = radius,
        )
    }
    // Light coming in through the top-left of the glass...
    .innerShadow(CircleShape) {
        val lift = drop.lift.value.coerceAtLeast(0f)
        radius = 6.dp.toPx()
        color = Color.White
        alpha = 0.20f + 0.22f * lift
        offset = Offset(1.5.dp.toPx(), 2.dp.toPx())
    }
    // ...and a darker bottom edge, so the drop looks round, not flat.
    .innerShadow(CircleShape) {
        radius = 9.dp.toPx()
        color = Color.Black
        alpha = 0.28f
        offset = Offset(0f, -3.dp.toPx())
    }
    .drawWithContent {
        drawContent()
        val lift = drop.lift.value.coerceAtLeast(0f)
        val radius = CornerRadius(size.height / 2f)
        // The rim: bright where the light hits (top left), faint at the sides, a soft
        // glint again at the bottom right.
        drawRoundRect(
            brush = Brush.linearGradient(
                0f to Color.White.copy(alpha = 0.55f + 0.25f * lift),
                0.45f to Color.White.copy(alpha = 0.06f),
                1f to Color.White.copy(alpha = 0.28f + 0.2f * lift),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
            cornerRadius = radius,
            style = Stroke(width = 1.dp.toPx()),
        )
        // The shine spot near the top left.
        drawRoundRect(
            brush = Brush.radialGradient(
                0f to Color.White.copy(alpha = 0.20f + 0.18f * lift),
                1f to Color.Transparent,
                center = Offset(size.width * 0.3f, size.height * 0.22f),
                radius = size.height * 0.6f,
            ),
            cornerRadius = radius,
        )
    }
