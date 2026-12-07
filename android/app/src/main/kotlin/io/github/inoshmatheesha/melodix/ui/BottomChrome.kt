package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.TabBarShrink
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.roundToInt

/** Space between the Home circle and the mini player pill in the slim row. */
private val SlimGap = 8.dp

/**
 * The bottom of the shell: the mini player above the floating tab bar.
 *
 * Scrolling a page down ([collapsed]) folds them into one slim row: the bar closes
 * around Home into a small circle on the left, and the mini player shrinks into a pill
 * beside it (cover, scrolling title, play). Height, width, corners and position all
 * move together on one spring; the tab labels and the parts that go away fade.
 * Scrolling up opens them again. Without a song there is no mini player, and the bar
 * only gets a little lower with its labels faded.
 *
 * The spring is read only while measuring and drawing: folding never recomposes.
 *
 * Held sideways ([sideBarWidth] set), there is room for one row only: the bar (that
 * wide) sits on the left and the mini player beside it on the right. Without a song the
 * bar is centred. Scrolling down only makes the bar a little lower, without its labels;
 * nothing folds into a circle.
 *
 * @param bar the tab bar, given how compact (labels) and how folded (circle) to be.
 * @param mini the mini player, given how compact to be; null when nothing is loaded.
 * @param sideBarWidth the bar's glass width when held sideways; null in portrait.
 */
@Composable
internal fun BottomChrome(
    collapsed: Boolean,
    barBottomGap: Dp,
    bar: @Composable (compact: () -> Float, pill: () -> Float) -> Unit,
    mini: (@Composable (compact: () -> Float) -> Unit)?,
    modifier: Modifier = Modifier,
    sideBarWidth: Dp? = null,
) {
    val motion = MelodixTheme.motion
    val chromeGap = MelodixTheme.spacing.chromeGap
    val fold = remember { Animatable(0f) }
    LaunchedEffect(collapsed) {
        fold.animateTo(if (collapsed) 1f else 0f, if (motion.reduced) snap() else FoldSpring)
    }
    // The mini player coming and going (a song loaded, or nothing left).
    val hasMini = mini != null
    val miniIn = remember { Animatable(if (hasMini) 1f else 0f) }
    LaunchedEffect(hasMini) { miniIn.animateTo(if (hasMini) 1f else 0f, if (motion.reduced) snap() else FoldSpring) }

    val compact = { fold.value }
    // Without a mini player there is nothing to share the row with: no circle.
    // Sideways the two already share one row: no circle either.
    val pill = if (sideBarWidth != null) NoPill else { { fold.value * miniIn.value } }

    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            androidx.compose.foundation.layout.Box(Modifier.layoutId("bar")) { bar(compact, pill) }
            if (mini != null) {
                androidx.compose.foundation.layout.Box(Modifier.layoutId("mini")) { mini(pill) }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val f = fold.value
        val p = pill()
        val side = MelodixChrome.SideInset.roundToPx()
        val gapBottom = barBottomGap.roundToPx()

        val miniMeasurable = measurables.firstOrNull { it.layoutId == "mini" }

        if (sideBarWidth != null) {
            // Sideways: the bar on the left (centred while there is no song), the mini
            // player beside it, both centred on the same line.
            val barGlass = sideBarWidth.roundToPx()
            val bar = measurables.first { it.layoutId == "bar" }.measure(Constraints(maxWidth = barGlass + side * 2))
            val barTop = height - gapBottom - bar.height
            val barLeft = lerp((width - barGlass) / 2f, side.toFloat(), miniIn.value).roundToInt()
            val miniX = side + barGlass + SlimGap.roundToPx()
            val miniWidth = (width - side - miniX).coerceAtLeast(1)
            val miniHeight = MelodixChrome.MiniPlayerHeight.roundToPx()
            val mini = miniMeasurable?.measure(Constraints.fixed(miniWidth, miniHeight))
            return@Layout layout(width, height) {
                bar.place(barLeft - side, barTop)
                mini?.place(miniX, barTop + (bar.height - miniHeight) / 2)
            }
        }

        val bar = measurables.first { it.layoutId == "bar" }.measure(Constraints(maxWidth = width))
        val barTop = height - gapBottom - bar.height
        val full = width - side * 2
        // The Home circle is as wide as the folded bar is high.
        val circle = (MelodixChrome.TabBarHeight - TabBarShrink).roundToPx()
        val miniWidth = lerp(full.toFloat(), (full - circle - SlimGap.roundToPx()).toFloat(), p).roundToInt()
        val miniHeight = lerp(MelodixChrome.MiniPlayerHeight.toPx(), circle.toFloat(), p).roundToInt()
        val mini = miniMeasurable?.measure(Constraints.fixed(miniWidth.coerceAtLeast(1), miniHeight))
        // Open: above the bar. Folded: in the bar's row, beside the circle.
        val miniTopOpen = height - gapBottom - MelodixChrome.TabBarHeight.roundToPx() -
            chromeGap.roundToPx() - MelodixChrome.MiniPlayerHeight.roundToPx() +
            // The bar is lower while folded without a circle; the mini player follows it.
            (TabBarShrink.toPx() * f * (1f - p)).roundToInt()
        val miniTopFolded = barTop + (bar.height - miniHeight) / 2
        val miniX = side + lerp(0f, (circle + SlimGap.roundToPx()).toFloat(), p).roundToInt()
        val miniY = lerp(miniTopOpen.toFloat(), miniTopFolded.toFloat(), p).roundToInt()

        layout(width, height) {
            bar.place(0, barTop)
            mini?.place(miniX, miniY)
        }
    }
}

/** Sideways: the bar never folds into a circle. */
private val NoPill: () -> Float = { 0f }

/** Folding and opening: quick, with a little bounce. */
private val FoldSpring = spring<Float>(dampingRatio = 0.8f, stiffness = 420f)

private fun lerp(start: Float, stop: Float, fraction: Float) = start + (stop - start) * fraction
