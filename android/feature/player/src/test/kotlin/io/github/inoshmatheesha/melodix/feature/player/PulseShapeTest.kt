package io.github.inoshmatheesha.melodix.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cover's bass pulse: only a gentle scale of the cover itself. */
class PulseShapeTest {

    @Test
    fun silenceOrZeroStrengthKeepsTheCoverStill() {
        assertEquals(1f, PulseShape.scale(level = 0f, punch = 0f, strength = 1f), 0f)
        assertEquals(1f, PulseShape.scale(level = 1f, punch = 1f, strength = 0f), 0f)
    }

    @Test
    fun theBiggestBeatStaysSmall() {
        val max = PulseShape.scale(level = 1f, punch = 1f, strength = 1f)
        assertEquals(1f + PulseShape.SWELL + PulseShape.PUNCH, max, 1e-6f)
        assertTrue("a pulse, not a jump", max <= 1.12f)
    }

    @Test
    fun strengthScalesTheMoveAndOutOfRangeValuesAreClamped() {
        val full = PulseShape.scale(0.5f, 0f, 1f) - 1f
        val half = PulseShape.scale(0.5f, 0f, 0.5f) - 1f
        assertEquals(full / 2, half, 1e-6f)
        assertEquals(PulseShape.scale(1f, 1f, 1f), PulseShape.scale(5f, 5f, 5f), 0f)
        assertEquals(1f, PulseShape.scale(-1f, -1f, 1f), 0f)
    }
}
