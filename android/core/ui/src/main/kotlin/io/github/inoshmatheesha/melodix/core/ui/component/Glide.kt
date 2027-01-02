package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A number on a spring whose goal may change on every frame, such as something that
 * follows a finger. An `Animatable` can't do that: each `animateTo` starts over, and its
 * first frame doesn't move, so with a new goal every frame it stands still. This is one
 * motion that carries on from where it is, at the speed it has, whatever the goal does.
 */
@Stable
internal class Glide(start: Float, private val scope: CoroutineScope) {
    var value by mutableFloatStateOf(start)
        private set

    /** Per second. */
    var velocity = 0f
        private set
    var target = start
        private set

    private var spring = FloatSpringSpec()
    private var job: Job? = null

    fun to(goal: Float, spring: FloatSpringSpec) {
        target = goal
        this.spring = spring
        if (job?.isActive != true) job = scope.launch { run() }
    }

    /** A push away from where it rests: it swings out at [speed] (per second) and back. */
    fun kick(speed: Float, spring: FloatSpringSpec) {
        velocity = speed
        to(target, spring)
    }

    fun jumpTo(goal: Float) {
        job?.cancel()
        target = goal
        rest()
    }

    private suspend fun run() {
        // The phone's own animation speed setting; 0 = animations off.
        val slower = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        if (slower > 0f) {
            var last = withFrameNanos { it }
            while (abs(target - value) > 0.001f || abs(velocity) > 0.02f) {
                withFrameNanos { now ->
                    // After a slow frame it carries on from there instead of leaping ahead.
                    step(((now - last) / slower).toLong().coerceIn(0L, LongestStep))
                    last = now
                }
            }
        }
        rest()
    }

    private fun step(nanos: Long) {
        val from = value
        val speed = velocity
        velocity = spring.getVelocityFromNanos(nanos, from, target, speed)
        value = spring.getValueFromNanos(nanos, from, target, speed)
    }

    private fun rest() {
        velocity = 0f
        value = target
    }

    private companion object {
        /** Two frames at 60 Hz. */
        const val LongestStep = 33_400_000L
    }
}
