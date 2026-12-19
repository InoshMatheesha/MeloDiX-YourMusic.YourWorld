package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.inoshmatheesha.melodix.R
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.core.ui.theme.SoraFamily
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Where the launch screen drew its icon (splash_tile), in window pixels: the centre and
 * the side of the whole 108-unit canvas.
 */
@Immutable
data class SplashSpot(val centerX: Float, val centerY: Float, val size: Float)

/**
 * The end of the launch screen, drawn over the app on a cold start: the same tile in the
 * same spot (so the hand-over can't be seen), a light sweeping across it, the wordmark,
 * then everything fades away into Home. About a second; a short fade with reduce motion.
 * Touches wait until it is gone.
 *
 * @param onShown its first frame is up (the launch screen's own view can go).
 * @param onDone it has finished and can be taken away.
 */
@Composable
fun SplashIntro(spot: SplashSpot, onShown: () -> Unit, onDone: () -> Unit) {
    val reduced = MelodixTheme.motion.reduced
    val total = if (reduced) REDUCED_MS else TOTAL_MS
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        onShown()
        progress.animateTo(1f, tween(total, easing = LinearEasing))
        onDone()
    }
    // Elapsed milliseconds. Read only in layout and draw, so the animation never recomposes.
    val ms = { progress.value * total }
    val fadeFrom = if (reduced) 0f else FADE_FROM_MS

    val tile = painterResource(R.drawable.splash_tile)
    val background = MaterialTheme.colorScheme.background
    // The tile inside the 108 canvas: 48 wide, corners 13.5 (see splash_tile.xml).
    val half = spot.size * 24f / 108f
    val corner = spot.size * 13.5f / 108f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clearAndSetSemantics { }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .drawBehind {
                // The background clears last, so the tile never hangs see-through over Home.
                drawRect(background, alpha = 1f - FastOutSlowInEasing.transform(phase(ms(), fadeFrom, total.toFloat())))
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val t = ms()
            val tileAlpha = tileAlpha(t, fadeFrom, total)
            // A small "hello" bump at the start, and a gentle zoom while fading away.
            val bump = if (reduced) 0f else sin(PI.toFloat() * phase(t, 0f, BUMP_MS)) * 0.05f
            val zoom = 1f + bump + phase(t, fadeFrom, total.toFloat()) * 0.12f
            val center = Offset(spot.centerX, spot.centerY)
            scale(zoom, pivot = center) {
                translate(spot.centerX - spot.size / 2f, spot.centerY - spot.size / 2f) {
                    with(tile) { draw(Size(spot.size, spot.size), alpha = tileAlpha) }
                }
                // The light: a slanted white band crossing the tile once.
                val sweep = phase(t, SWEEP_FROM_MS, SWEEP_TO_MS)
                if (!reduced && sweep > 0f && sweep < 1f) {
                    val shape = Path().apply {
                        addRoundRect(RoundRect(center.x - half, center.y - half, center.x + half, center.y + half, CornerRadius(corner)))
                    }
                    clipPath(shape) {
                        val band = half * 0.7f
                        val x = center.x - half * 2f + FastOutSlowInEasing.transform(sweep) * half * 4f
                        val slant = half * 0.6f
                        val path = Path().apply {
                            moveTo(x - band / 2f + slant, center.y - half)
                            lineTo(x + band / 2f + slant, center.y - half)
                            lineTo(x + band / 2f - slant, center.y + half)
                            lineTo(x - band / 2f - slant, center.y + half)
                            close()
                        }
                        drawPath(
                            path,
                            Brush.horizontalGradient(
                                0f to Color.Transparent,
                                0.5f to Color.White.copy(alpha = 0.32f),
                                1f to Color.Transparent,
                                startX = x - band / 2f - slant,
                                endX = x + band / 2f + slant,
                            ),
                        )
                    }
                }
            }
        }
        if (!reduced) {
            Text(
                text = WORDMARK,
                color = WordmarkColor,
                fontFamily = SoraFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                letterSpacing = 0.35.em,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val text = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            // Centred under the tile; the letter spacing also trails the last letter.
                            val trailing = (18.sp.toPx() * 0.35f) / 2f
                            text.place(
                                (spot.centerX - text.width / 2f + trailing).roundToInt(),
                                (spot.centerY + half + WordmarkGap.toPx()).roundToInt(),
                            )
                        }
                    }
                    .graphicsLayer {
                        val shown = FastOutSlowInEasing.transform(phase(ms(), WORDMARK_FROM_MS, WORDMARK_TO_MS))
                        alpha = shown * tileAlpha(ms(), fadeFrom, total)
                        translationY = (1f - shown) * 10.dp.toPx()
                    },
            )
        }
    }
}

/** The tile and wordmark fade out in the first 60% of the fade, ahead of the background. */
private fun tileAlpha(t: Float, fadeFrom: Float, total: Int): Float =
    1f - phase(t, fadeFrom, fadeFrom + (total - fadeFrom) * 0.6f)

/** How far [t] is from [from] to [to], from 0 to 1. */
private fun phase(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

private const val WORDMARK = "MELODIX"
private val WordmarkColor = Color(0xFFE8E8EC)
private val WordmarkGap = 22.dp

private const val TOTAL_MS = 1150
private const val REDUCED_MS = 250
private const val BUMP_MS = 280f
private const val SWEEP_FROM_MS = 140f
private const val SWEEP_TO_MS = 760f
private const val WORDMARK_FROM_MS = 180f
private const val WORDMARK_TO_MS = 540f
private const val FADE_FROM_MS = 820f
