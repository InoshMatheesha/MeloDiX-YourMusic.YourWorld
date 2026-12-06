package io.github.inoshmatheesha.melodix.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The little level bars beside the playing song. */
class PlayingBarsTest {

    @Test
    fun barsStayBetweenLowAndFull() {
        for (bar in 0..3) {
            for (ms in 0L..2_000L step 7) {
                val level = barLevel(ms, bar)
                assertTrue("bar $bar at $ms ms: $level", level in 0.3f..1f)
            }
        }
    }

    @Test
    fun eachBarRepeatsEvery840Ms() {
        for (bar in 0..3) {
            assertEquals(barLevel(100, bar), barLevel(100 + 840, bar), 1e-6f)
        }
        // Low at the start of its cycle, full half way through.
        assertEquals(0.3f, barLevel(0, 0), 1e-6f)
        assertEquals(1f, barLevel(420, 0), 1e-6f)
    }

    @Test
    fun theBarsDoNotMoveTogether() {
        assertNotEquals(barLevel(200, 0), barLevel(200, 1))
        // Bar 1 is the same move as bar 0, 180 ms later.
        assertEquals(barLevel(300, 0), barLevel(480, 1), 1e-6f)
    }
}
