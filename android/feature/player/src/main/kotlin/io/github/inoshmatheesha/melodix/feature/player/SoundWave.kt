package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.player.SoundMix
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * A sound drawn as a wave. Slow sounds are long waves and fast ones short, bass makes it
 * tall, highs put ripples on it, reverb leaves fading lines behind it, echo repeats it,
 * a muffled sound is smooth, and with the singer taken out its middle is flat.
 */
internal class WaveShape(mix: SoundMix) {
    val pace = mix.playbackSpeed
    private val waves = 2.3f * mix.playbackPitch.pow(2.2f) * mix.tempo.pow(1.6f)
    private val tall = (0.74f + mix.bass * 0.03f).coerceIn(0.35f, 1f)
    private val ripple = ((0.13f + mix.treble * 0.03f + mix.voice * 0.03f) * (1f - mix.muffle)).coerceIn(0f, 0.4f)
    private val gap = mix.lessVocals * 0.9f
    private val rough = mix.tape * 0.07f
    val trail = maxOf(mix.reverb, mix.orbit * 0.35f)
    val echo = mix.echo
    val orbit = mix.orbit

    /** The height (-1..1) at [u] (0..1) along the wave, [phase] into its movement. */
    fun at(u: Float, phase: Float): Float {
        // Flat at both ends.
        val ends = sin(PI.toFloat() * u)
        val middle = 1f - gap * exp(-(u - 0.5f) * (u - 0.5f) * 38f)
        val x = TURN * waves * u
        val body = 0.72f * sin(x - phase) + 0.28f * sin(x * 1.63f + phase * 0.7f + 1f)
        val fine = ripple * sin(x * 5.1f - phase * 1.9f) + rough * sin(u * 310f + phase * 3f)
        return (body * tall + fine) * ends * middle
    }
}

private const val TURN = 2 * PI.toFloat()

/** Draws [shape] into [path] across [size], or something between [other] (0) and [shape] (1). */
private fun trace(path: Path, shape: WaveShape, other: WaveShape?, blend: Float, size: Size, phase: Float, height: Float, step: Float) {
    path.rewind()
    val mid = size.height / 2
    val points = (size.width / step).toInt()
    for (i in 0..points) {
        val u = i / points.toFloat()
        var y = shape.at(u, phase)
        if (other != null) y = other.at(u, phase).let { it + (y - it) * blend }
        val py = mid - y * height * mid
        if (i == 0) path.moveTo(0f, py) else path.lineTo(u * size.width, py)
    }
}

/** The small, still wave on a preset's card. Drawn once, then kept. */
internal fun Modifier.stillWave(mix: SoundMix, color: () -> Color): Modifier = drawWithCache {
    val shape = WaveShape(mix)
    val line = Path().also { trace(it, shape, null, 1f, size, STILL_PHASE, 0.9f, 1.5.dp.toPx()) }
    val behind = if (shape.trail > 0.05f || shape.echo > 0f) {
        List(2) { n ->
            Path().also { trace(it, shape, null, 1f, size, STILL_PHASE - (n + 1) * 0.55f, 0.9f - 0.12f * n, 1.5.dp.toPx()) }
        }
    } else {
        emptyList()
    }
    val stroke = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    onDrawBehind {
        val c = color()
        behind.forEachIndexed { n, path -> drawPath(path, c, alpha = maxOf(shape.trail, shape.echo) * (0.6f - 0.25f * n), style = stroke) }
        drawPath(line, c, style = stroke)
    }
}

/**
 * The big wave of the sound that is heard. It moves with the music (its bass, from
 * [level]) and flows from one sound's shape into the next. It only runs while music
 * plays, and only redraws: nothing is composed again.
 */
@Composable
internal fun Modifier.liveWave(mix: SoundMix, playing: Boolean, level: () -> Float, from: Color, to: Color): Modifier {
    val motion = MelodixTheme.motion
    val blend = remember { Animatable(1f) }
    val shapes = remember { Shapes(WaveShape(mix)) }
    LaunchedEffect(mix) {
        if (shapes.mix == null) shapes.mix = mix
        if (shapes.mix == mix) return@LaunchedEffect
        // A quick second change starts from the shape that is mostly there.
        if (blend.value > 0.5f) shapes.old = shapes.new
        shapes.new = WaveShape(mix)
        shapes.mix = mix
        blend.snapTo(0f)
        blend.animateTo(1f, motion.gentle())
    }

    var phase by remember { mutableFloatStateOf(STILL_PHASE) }
    var swell by remember { mutableFloatStateOf(0f) }
    val bass by rememberUpdatedState(level)
    val reduced = motion.reduced
    LaunchedEffect(playing, reduced) {
        if (!playing || reduced) {
            swell = 0f
            return@LaunchedEffect
        }
        var last = withInfiniteAnimationFrameNanos { it }
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                val s = ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                phase += s * 2.1f * shapes.new.pace
                // Up at once with a kick, down softly.
                val beat = bass()
                swell += (beat - swell) * (1f - exp(-s * if (beat > swell) 22f else 5f))
            }
        }
    }

    return drawWithCache {
        val path = Path()
        val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val thin = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        // The ends fade out.
        val brush = Brush.horizontalGradient(
            0f to from.copy(alpha = 0f), 0.16f to from, 0.84f to to, 1f to to.copy(alpha = 0f),
        )
        val step = 3.dp.toPx()
        onDrawBehind {
            val new = shapes.new
            val b = blend.value.coerceIn(0f, 1.1f)
            val old = shapes.old.takeIf { b != 1f }
            val height = 0.72f + 0.26f * swell
            fun mixed(of: (WaveShape) -> Float) = if (old == null) of(new) else of(old) + (of(new) - of(old)) * b
            val trail = mixed { it.trail }.coerceIn(0f, 1f)
            val echo = mixed { it.echo }.coerceIn(0f, 1f)
            val orbit = mixed { it.orbit }.coerceIn(0f, 1f)

            // Always a hint of depth behind the line; much more with reverb.
            for (n in (if (trail > 0.03f) TRAILS else 1) downTo 1) {
                val alpha = (0.10f + 0.55f * trail) * (1f - (n - 1f) / TRAILS)
                trace(path, new, old, b, size, phase - n * (0.16f + 0.30f * trail), height * (1f - 0.10f * n), step)
                drawPath(path, brush, alpha = alpha, style = thin)
            }
            if (echo > 0.01f) {
                translate(left = size.width * 0.07f) {
                    trace(path, new, old, b, size, phase - 1.4f, height * 0.55f, step)
                    drawPath(path, brush, alpha = echo, style = thin)
                }
            }
            trace(path, new, old, b, size, phase, height, step)
            drawPath(path, brush, style = stroke)

            if (orbit > 0.01f) {
                // A dot that circles around the wave: smaller and dimmer when it is behind.
                val turn = phase * 0.33f
                val front = 0.5f + 0.5f * sin(turn + PI.toFloat() / 2)
                drawCircle(
                    color = to,
                    radius = (2.5f + 3f * front).dp.toPx(),
                    center = Offset(
                        size.width * (0.5f + 0.40f * sin(turn)),
                        size.height * (0.5f + 0.34f * (front * 2 - 1)),
                    ),
                    alpha = orbit * (0.35f + 0.65f * front),
                )
            }
        }
    }
}

private class Shapes(var new: WaveShape) {
    var old: WaveShape = new
    var mix: SoundMix? = null
}

/** A good-looking moment of the wave for when it stands still. */
private const val STILL_PHASE = 0.9f
private const val TRAILS = 3
