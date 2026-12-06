package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.inoshmatheesha.melodix.core.player.BassMeter
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The cover's bass pulse: the round cover itself swells with the bass and gives a
 * quick punch on each kick drum. Nothing else moves. Updated once per frame and only
 * read in the cover's graphics layer, so the pulse never recomposes.
 */
@Stable
internal class BassPulse {
    /** The bass now, smoothed: 0 = still, 1 = the loudest hit lately. */
    var level by mutableFloatStateOf(0f)
        internal set

    /** A short push on each kick, fading in a fraction of a second: 0..1. */
    var punch by mutableFloatStateOf(0f)
        internal set

    /** The cover's size now (1 = still) for a pulse [strength] of 0..1. */
    fun scale(strength: Float): Float = PulseShape.scale(level, punch, strength)
}

/** How far the cover moves, kept apart so it can be tested. */
internal object PulseShape {
    /** Growth with the bass at full strength (8%). */
    const val SWELL = 0.08f

    /** Extra growth on a kick at full strength. */
    const val PUNCH = 0.03f

    fun scale(level: Float, punch: Float, strength: Float): Float {
        val s = strength.coerceIn(0f, 1f)
        return 1f + s * (SWELL * level.coerceIn(0f, 1f) + PUNCH * punch.coerceIn(0f, 1f))
    }
}

/**
 * Runs the pulse while [active] (Now Playing open with its big cover). It follows the
 * [meter] while music plays, breathes gently when the meter hears nothing, and settles
 * to still when paused. Off with reduce motion.
 */
@Composable
internal fun rememberBassPulse(meter: BassMeter, playing: Boolean, active: Boolean): BassPulse {
    val pulse = remember { BassPulse() }
    val reduced = MelodixTheme.motion.reduced
    LaunchedEffect(meter, playing, active, reduced) {
        if (!active || reduced) {
            pulse.level = 0f
            pulse.punch = 0f
            return@LaunchedEffect
        }
        var last = 0L
        var lastKicks = meter.kicks()
        while (true) {
            // An endless animation: UI tests pause it (so the screen can settle), the app never does.
            val now = withInfiniteAnimationFrameNanos { it }
            val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            val hears = meter.hasSignal()
            val target = when {
                !playing -> 0f
                hears -> meter.level()
                else -> breathing(now)
            }
            // Quick to rise (a hit), slower to fall (it rings out): frame-rate independent.
            val seconds = if (target > pulse.level) ATTACK_S else RELEASE_S
            pulse.level += (target - pulse.level) * (1f - exp(-dt / seconds))
            // A kick pushes the cover out at once; the push then fades away.
            val kicks = meter.kicks()
            pulse.punch = if (playing && hears && kicks > lastKicks) 1f else pulse.punch * exp(-dt / PUNCH_S)
            lastKicks = maxOf(lastKicks, kicks)
            // Paused and settled: stop asking for frames until it plays again.
            if (!playing && pulse.level < 0.003f && pulse.punch < 0.003f) {
                pulse.level = 0f
                pulse.punch = 0f
                break
            }
        }
    }
    return pulse
}

/** A slow, calm in-and-out for songs the meter cannot hear (about one breath per 4 s). */
private fun breathing(nowNanos: Long): Float {
    val t = (nowNanos / 1e9) * (2 * PI / BREATH_S)
    return (0.22 + 0.14 * sin(t)).toFloat()
}

private const val ATTACK_S = 0.035f
private const val RELEASE_S = 0.16f
private const val PUNCH_S = 0.11f
private const val BREATH_S = 4.2
