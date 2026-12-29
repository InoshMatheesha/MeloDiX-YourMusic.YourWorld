package io.github.inoshmatheesha.melodix.core.ui.component

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.pow

/**
 * The shape of a menu growing out of its button: a round drop at the button, an egg on
 * the way up (its top runs ahead, its bottom follows), a rounded panel at the end.
 */
internal object LiquidMenuShape {
    /** Below 1, the sides open a little before the bottom has followed. */
    const val WIDEN = 0.75f

    /**
     * @param lead how far the top edge is, 0..1 (a little past 1 while it bounces).
     * @param follow the same for the bottom and the sides.
     * @param menu where the open menu is. @param anchor the button's centre.
     * @param drop the drop's radius at the button. @param corner the open menu's corners.
     */
    fun frame(lead: Float, follow: Float, menu: Rect, anchor: Offset, drop: Float, corner: Float): Frame {
        val wide = if (follow <= 0f) 0f else follow.pow(WIDEN)
        val rect = Rect(
            left = lerp(anchor.x - drop, menu.left, wide),
            top = lerp(anchor.y - drop, menu.top, lead),
            right = lerp(anchor.x + drop, menu.right, wide),
            bottom = lerp(anchor.y + drop, menu.bottom, follow),
        )
        // Round until it is well on its way, then it squares up into the panel.
        val square = smooth((follow - 0.35f) / 0.6f)
        return Frame(
            rect = rect,
            radiusX = lerp(rect.width / 2f, minOf(corner, rect.width / 2f), square),
            topRadius = lerp(rect.height * 0.42f, minOf(corner, rect.height / 2f), square),
            bottomRadius = lerp(rect.height * 0.58f, minOf(corner, rect.height / 2f), square),
        )
    }

    /** The outline's box and its corners (each a quarter of an ellipse). */
    data class Frame(val rect: Rect, val radiusX: Float, val topRadius: Float, val bottomRadius: Float)

    fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}

private fun Path.menu(f: LiquidMenuShape.Frame) {
    val (l, t, r, b) = f.rect
    // How far a curve's handles reach to draw a quarter of an ellipse.
    val k = 1f - 0.5523f
    val x = f.radiusX
    val top = f.topRadius
    val bottom = f.bottomRadius
    rewind()
    moveTo(l + x, t)
    lineTo(r - x, t)
    cubicTo(r - x * k, t, r, t + top * k, r, t + top)
    lineTo(r, b - bottom)
    cubicTo(r, b - bottom * k, r - x * k, b, r - x, b)
    lineTo(l + x, b)
    cubicTo(l + x * k, b, l, b - bottom * k, l, b - bottom)
    lineTo(l, t + top)
    cubicTo(l, t + top * k, l + x * k, t, l + x, t)
    close()
}

/**
 * A frosted-glass menu that flows out of a button like a drop of water and back into it.
 * Its content comes out of a blur as the glass opens up.
 *
 * Everything is laid out once, at its final size. The animation is read only while
 * drawing, so it never measures or recomposes anything.
 *
 * @param endOffset from the parent's right side to the menu's right side.
 * @param bottomOffset from the parent's bottom to the menu's bottom.
 * @param anchorEnd from the menu's right side to the button's centre.
 * @param anchorBottom from the parent's bottom to the button's centre.
 */
@Composable
fun BoxScope.LiquidMenu(
    visible: Boolean,
    width: Dp,
    endOffset: Dp,
    bottomOffset: Dp,
    anchorEnd: Dp,
    anchorBottom: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = MelodixTheme.motion.reduced
    val lead = remember { Animatable(if (visible) 1f else 0f) }
    val follow = remember { Animatable(if (visible) 1f else 0f) }
    var present by remember { mutableStateOf(visible) }
    LaunchedEffect(visible, reduced) {
        if (visible) present = true
        val to = if (visible) 1f else 0f
        if (reduced) {
            lead.snapTo(to)
            follow.snapTo(to)
        } else {
            coroutineScope {
                launch { lead.animateTo(to, if (visible) OpenLead else Close) }
                launch { follow.animateTo(to, if (visible) OpenFollow else Close) }
            }
        }
        if (!visible) present = false
    }
    if (!visible && !present) return

    val glass = MelodixTheme.glass
    val path = remember { Path() }
    // Room around the menu for the bounce, and below it down to the button.
    val below = bottomOffset - anchorBottom + DropRadius
    Box(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = (endOffset - Bounce).coerceAtLeast(0.dp), bottom = anchorBottom - DropRadius)
            .drawWithContent {
                val room = Bounce.toPx()
                val menu = Rect(room, room, size.width - room, size.height - below.toPx())
                val f = LiquidMenuShape.frame(
                    lead = lead.value,
                    follow = follow.value,
                    menu = menu,
                    anchor = Offset(menu.right - anchorEnd.toPx(), size.height - DropRadius.toPx()),
                    drop = DropRadius.toPx(),
                    corner = MelodixCorners.ExtraLarge.toPx(),
                )
                path.menu(f)
                val liquid = (1f - follow.value).coerceIn(0f, 1f)
                clipPath(path) {
                    this@drawWithContent.drawContent()
                    // A bright drop first; it clears as the menu opens.
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.075f + 0.30f * liquid),
                            1f to Color.White.copy(alpha = 0.10f * liquid),
                            startY = f.rect.top,
                            endY = f.rect.bottom,
                        ),
                    )
                }
                drawPath(path, Color.White.copy(alpha = 0.13f + 0.27f * liquid), style = Stroke(1.dp.toPx()))
            },
    ) {
        // The glass in its own layer: it is blurred once, not again for every frame.
        Box(Modifier.matchParentSize().graphicsLayer {}.glassBackdrop(glass.thickTint))
        Column(
            modifier = Modifier
                .padding(start = Bounce, top = Bounce, end = Bounce, bottom = below)
                .graphicsLayer {
                    val open = follow.value.coerceIn(0f, 1f)
                    alpha = LiquidMenuShape.smooth((open - 0.18f) / 0.45f)
                    // It grows with the glass and rides on its left edge, so no icon is cut off.
                    val grow = LiquidMenuShape.lerp(0.72f, 1f, open)
                    scaleX = grow
                    scaleY = grow
                    transformOrigin = TransformOrigin(0f, 1f)
                    val closedLeft = size.width - (anchorEnd + DropRadius).toPx()
                    translationX = closedLeft * (1f - open.pow(LiquidMenuShape.WIDEN))
                    val haze = ContentBlur.toPx() * (1f - LiquidMenuShape.smooth(open / 0.9f))
                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && haze > 0.5f) {
                        BlurEffect(haze, haze, TileMode.Decal)
                    } else {
                        null
                    }
                }
                .then(modifier)
                .width(width)
                .padding(vertical = MelodixTheme.spacing.l),
            content = content,
        )
    }
}

/** The drop's radius where it leaves the button. */
private val DropRadius = 22.dp

/** Room around the menu, so its bounce is not cut off. */
private val Bounce = 16.dp

/** How blurred the content is when it first shows. */
private val ContentBlur = 10.dp

/** The top edge: ahead, with a small bounce. */
private val OpenLead = spring(dampingRatio = 0.78f, stiffness = 330f, visibilityThreshold = 0.001f)

/** The bottom and the sides: just behind it. */
private val OpenFollow = spring(dampingRatio = 0.86f, stiffness = 230f, visibilityThreshold = 0.001f)

/** Closing: straight back into the button. */
private val Close = spring(dampingRatio = 1f, stiffness = 650f, visibilityThreshold = 0.01f)
