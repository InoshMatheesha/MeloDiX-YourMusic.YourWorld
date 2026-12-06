package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/**
 * How far the top pill and the tab bar have tucked away, like the old app: scrolling
 * a page down slides the search pill up and shrinks the bar (its labels fade); any
 * scroll up brings them back. When a scroll stops half way, they settle to the nearer end.
 *
 * It only watches how far the page really scrolled (it never takes scroll for itself),
 * and [fraction] is read while drawing and placing, so it never recomposes the shell.
 *
 * @param distancePx how much page scroll tucks the chrome away completely.
 * @param barSwitchPx how far to scroll one way before the bottom bar folds or opens.
 */
@Stable
class ChromeCollapse(private val distancePx: Float, private val barSwitchPx: Float) {

    private var collapsedPx by mutableFloatStateOf(0f)

    /**
     * The bottom bar: true after scrolling down a little (it folds into the slim row),
     * false after scrolling up a little or at the top. The shell springs between the two.
     */
    var barCollapsed by mutableStateOf(false)
        private set

    // Scroll in one direction since it last changed, to ignore tiny wiggles.
    private var run = 0f

    /** Whether scrolling may tuck the chrome away (not on Search). */
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                collapsedPx = 0f
                barCollapsed = false
            }
        }

    /** 0 = everything shown, 1 = pill gone and bar small. */
    val fraction: Float get() = if (distancePx <= 0f) 0f else collapsedPx / distancePx

    /** Brings everything back at once (a new page was opened). */
    fun reset() {
        collapsedPx = 0f
        barCollapsed = false
        run = 0f
    }

    /** Opens the bar again (the More sheet was opened, ...). */
    fun expandBar() {
        barCollapsed = false
        run = 0f
    }

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (enabled && consumed.y != 0f) {
                // Content moving up (consumed.y < 0) tucks the chrome away.
                collapsedPx = (collapsedPx - consumed.y).coerceIn(0f, distancePx)
                // Same direction as before: add up; turned round: start again.
                run = if ((run < 0) == (consumed.y < 0)) run + consumed.y else consumed.y
                if (run < -barSwitchPx) barCollapsed = true
                if (run > barSwitchPx) barCollapsed = false
            }
            if (enabled && available.y > 0f) {
                // Pulled down at the very top of a page: show everything.
                collapsedPx = 0f
                barCollapsed = false
            }
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            settle()
            return Velocity.Zero
        }
    }

    /** Never stop half way: go to the nearer end. */
    private suspend fun settle() {
        if (!enabled || collapsedPx == 0f || collapsedPx == distancePx) return
        val target = if (collapsedPx > distancePx / 2) distancePx else 0f
        animate(collapsedPx, target, animationSpec = spring(stiffness = 600f)) { value, _ -> collapsedPx = value }
    }
}
