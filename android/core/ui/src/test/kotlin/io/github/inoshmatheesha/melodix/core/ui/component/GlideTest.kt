package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The motion of the tab bar's lens, frame by frame. */
class GlideTest {
    private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + clock)
    private val glide = Glide(0f, scope)
    private val spring = FloatSpringSpec(dampingRatio = 0.95f, stiffness = 2600f)
    private var now = 0L

    private fun frame(ms: Long = 16) {
        now += ms * 1_000_000
        clock.sendFrame(now)
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun aGoalThatMovesEveryFrameIsFollowedAllTheWay() {
        // A finger dragged from the first tab to the fifth in one second.
        for (i in 1..60) {
            val finger = 4f * i / 60
            val before = glide.value
            glide.to(finger, spring)
            frame()
            if (i > 2) assertTrue("stuck at frame $i", glide.value > before)
            if (i > 10) assertEquals(finger, glide.value, 0.25f)
        }
    }

    @Test
    fun itComesToRestExactlyOnItsGoal() {
        glide.to(2f, spring)
        repeat(60) { frame() }
        assertEquals(2f, glide.value, 0f)
        assertEquals(0f, glide.velocity, 0f)
        glide.to(1f, spring)
        repeat(60) { frame() }
        assertEquals(1f, glide.value, 0f)
    }

    @Test
    fun aSlowFrameDoesNotMakeItLeap() {
        val soft = FloatSpringSpec(dampingRatio = 0.88f, stiffness = 420f)
        glide.to(4f, soft)
        repeat(3) { frame() }
        val before = glide.value
        frame(ms = 200)
        assertTrue(glide.value - before < 1.6f)
        assertTrue(glide.value > before)
    }
}
