package io.github.inoshmatheesha.melodix.feature.player

import io.github.inoshmatheesha.melodix.core.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

/** How fast the line being sung fills up. */
class LyricsFillTest {

    private val line = LyricLine(10_000, "x".repeat(20)) // 20 letters: about 2.2 s of singing

    @Test
    fun fillsFromStartToEnd() {
        assertEquals(0f, fillProgress(line, 20_000, 9_000), 0f)
        assertEquals(0.5f, fillProgress(line, 20_000, 11_100), 0.001f)
        assertEquals(1f, fillProgress(line, 20_000, 13_000), 0f)
    }

    @Test
    fun aQuickNextLineSetsThePace() {
        // The next line comes 1 s later: the fill is done by then.
        assertEquals(0.5f, fillProgress(line, 11_000, 10_500), 0.001f)
    }

    @Test
    fun shortLinesStillTakeAMoment() {
        val short = LyricLine(0, "Oh")
        assertEquals(0.5f, fillProgress(short, 60_000, 600), 0.001f)
    }
}
