package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/**
 * A title that is too long scrolls slowly from right to left, again and again, with a
 * short pause at the start of each round and soft fades on both edges. A title that
 * fits stands still. With reduce motion on it does not scroll (the end is cut).
 *
 * Pass [moving] = false while music is paused: the title then rests at its start, so
 * nothing redraws (an endless scroll kept every screen drawing 60 frames a second).
 *
 * Put it on a single-line Text: `Text(title, maxLines = 1, modifier = Modifier.fadingMarquee())`.
 *
 * @param edge how wide the soft fade on each side is.
 * @param moving whether it scrolls (true while music plays).
 */
@Composable
fun Modifier.fadingMarquee(edge: Dp = 16.dp, moving: Boolean = true): Modifier {
    if (MelodixTheme.motion.reduced) return this
    return this
        // Draw into its own layer, so the edges can be faded out of it.
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = edge.toPx().coerceAtMost(size.width / 4)
            if (fade <= 0f) return@drawWithContent
            val left = fade / size.width
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    left to Color.Black,
                    1f - left to Color.Black,
                    1f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
        .basicMarquee(
            iterations = if (moving) Int.MAX_VALUE else 0,
            animationMode = MarqueeAnimationMode.Immediately,
            initialDelayMillis = 1_500,
            // The pause at the start of every round.
            repeatDelayMillis = 1_500,
            // Slow: about 30 dp a second.
            velocity = 30.dp,
            spacing = androidx.compose.foundation.MarqueeSpacing(48.dp),
        )
        // Room for the fades, so a title that fits is never faded.
        .padding(horizontal = edge)
}
