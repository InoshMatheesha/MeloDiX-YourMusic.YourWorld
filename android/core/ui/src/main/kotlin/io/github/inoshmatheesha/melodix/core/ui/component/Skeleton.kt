package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Offset
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import androidx.compose.foundation.shape.RoundedCornerShape
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/**
 * One shimmer clock shared by every skeleton on screen (cheaper than one each).
 * It only ticks while at least one skeleton is showing: a loaded screen asks for no frames.
 */
@Stable
private class ShimmerClock {
    /** How many skeletons are on screen right now. */
    var users by mutableIntStateOf(0)

    /** The running shimmer (0..1), or null when it stands still. */
    var running by mutableStateOf<State<Float>?>(null)

    /** Read only while drawing, so a tick never recomposes anything. */
    val progress: Float get() = running?.value ?: 0.5f
}

private val LocalShimmer = staticCompositionLocalOf { ShimmerClock() }

/**
 * Wrap a loading screen in this so all [SkeletonBox]es shimmer in sync.
 * With reduce motion on, the shimmer stands still.
 */
@Composable
fun ShimmerHost(content: @Composable () -> Unit) {
    val clock = remember { ShimmerClock() }
    val showing by remember { derivedStateOf { clock.users > 0 } }
    if (showing && !MelodixTheme.motion.reduced) ShimmerTicker(clock)
    CompositionLocalProvider(LocalShimmer provides clock, content = content)
}

/** The animation itself; it exists only while a skeleton is on screen. */
@Composable
private fun ShimmerTicker(clock: ShimmerClock) {
    val progress = rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerProgress",
    )
    DisposableEffect(clock, progress) {
        clock.running = progress
        onDispose { clock.running = null }
    }
}

/**
 * A grey placeholder shape that shimmers while content loads.
 * The animation is read only while drawing, so it never recomposes.
 */
@Composable
fun SkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(MelodixCorners.Small),
) {
    val base = MelodixTheme.colors.skeleton
    val clock = LocalShimmer.current
    DisposableEffect(clock) {
        clock.users++
        onDispose { clock.users-- }
    }
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                drawRect(base)
                val width = size.width
                val x = -width + clock.progress * width * 3f
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.06f), Color.Transparent),
                        start = Offset(x, 0f),
                        end = Offset(x + width, size.height),
                    ),
                )
            },
    )
}
