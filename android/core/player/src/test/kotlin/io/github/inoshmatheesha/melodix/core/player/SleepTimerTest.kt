package io.github.inoshmatheesha.melodix.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    private var now = 1_000L
    private val timer = SleepTimer { now }

    @Test
    fun countsDownToItsTime() {
        assertNull(timer.leftMs())
        timer.start(45)
        assertEquals(45 * 60_000L, timer.leftMs())
        now += 44 * 60_000L
        assertEquals(60_000L, timer.leftMs())
        now += 5 * 60_000L
        assertEquals(0L, timer.leftMs())
    }

    @Test
    fun theEndOfTheSongHasNoTime() {
        timer.start(5)
        timer.startEndOfSong()
        assertEquals(Sleep.EndOfSong, timer.state.value)
        assertNull(timer.leftMs())
        timer.cancel()
        assertEquals(Sleep.Off, timer.state.value)
    }

    @Test
    fun getsQuieterOnlyAtTheEnd() {
        assertEquals(1f, SleepRules.loudness(60_000), 0f)
        assertEquals(1f, SleepRules.loudness(SleepRules.FADE_MS), 0f)
        assertEquals(0f, SleepRules.loudness(0), 0f)
        val way = (0..12).map { SleepRules.loudness(SleepRules.FADE_MS - it * 1_000L) }
        assertTrue(way.zipWithNext().all { (a, b) -> b < a })
    }

    @Test
    fun showsStartedMinutes() {
        assertEquals(45, SleepRules.minutesLeft(45 * 60_000L))
        assertEquals(45, SleepRules.minutesLeft(44 * 60_000L + 1))
        assertEquals(1, SleepRules.minutesLeft(200))
        assertEquals(1, SleepRules.minutesLeft(0))
    }

    @Test
    fun theOriginalKeepsTheOwnMix() {
        val own = SoundChoice(own = SoundMix(bass = 4f))
        val original = own.copy(original = true)
        assertFalse(original.active)
        assertEquals(own.mix, original.copy(original = false).mix)
    }
}
