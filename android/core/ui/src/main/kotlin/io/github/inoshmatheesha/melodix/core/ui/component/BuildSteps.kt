package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/**
 * Builds a full page over a few frames instead of all in one, so opening it does not hold
 * up the animation that shows it. Returns how many of the page's [steps] parts to show
 * now: 1 at first, one more each frame. The page is still fading in then, so nobody sees
 * it fill up.
 *
 * @param atOnce show everything straight away: a page that opens scrolled down needs all
 *   its rows to find its place again.
 */
@Composable
fun rememberBuildSteps(steps: Int, atOnce: Boolean): Int {
    var built by remember { mutableIntStateOf(if (atOnce) steps else 1) }
    LaunchedEffect(steps) {
        while (built < steps) withFrameNanos { built++ }
    }
    return built
}
