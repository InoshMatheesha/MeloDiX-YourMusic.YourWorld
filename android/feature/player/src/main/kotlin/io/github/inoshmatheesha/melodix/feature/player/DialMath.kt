package io.github.inoshmatheesha.melodix.feature.player

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/** The sleep timer's ring in minutes: a full turn is [MAX], clockwise from the top. */
internal object DialMath {
    const val MIN = 5
    const val MAX = 120
    const val STEP = 5

    /** The minutes (0 until [MAX]) in the direction of ([x], [y]) from the ring's middle. */
    fun minutesAt(x: Float, y: Float): Float {
        val turn = atan2(x, -y) / (2 * PI.toFloat())
        return (if (turn < 0f) turn + 1f else turn) * MAX
    }

    /** How far the finger went from [from] to [to], the short way around. */
    fun turned(from: Float, to: Float): Float {
        val d = (to - from) % MAX
        return when {
            d > MAX / 2 -> d - MAX
            d < -MAX / 2 -> d + MAX
            else -> d
        }
    }

    /** Where a finger that lands at [at] takes the ring. The top is its end when that is nearer. */
    fun landed(at: Float, now: Float): Float = if (at < STEP / 2f && now > MAX / 2) MAX.toFloat() else at

    fun stepped(minutes: Float): Int = ((minutes / STEP).roundToInt() * STEP).coerceIn(MIN, MAX)
}
