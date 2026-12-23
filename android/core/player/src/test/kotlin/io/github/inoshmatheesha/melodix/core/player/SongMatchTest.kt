package io.github.inoshmatheesha.melodix.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SongMatchTest {
    private val rate = 48_000
    private val piece = rate * 2 / 5

    /** A few notes with some noise, [seconds] long. */
    private fun music(seconds: Int, seed: Int): ShortArray {
        val random = Random(seed)
        val notes = List(seconds * 4) { 110.0 * (1 + random.nextInt(12)) }
        return ShortArray(seconds * rate) {
            (6_000 * sin(2 * PI * notes[it * 4 / rate] * it / rate) + random.nextInt(-300, 300)).toInt().toShort()
        }
    }

    @Test
    fun findsThePieceToTheSample() {
        val song = music(6, seed = 1)
        for (at in listOf(0, 5, 100_003, song.size - piece)) {
            assertEquals(at, SongMatch.find(song.copyOfRange(at, at + piece), song, expected = 48_000))
        }
    }

    @Test
    fun findsItWhenTheDecoderSoundsALittleDifferent() {
        val song = music(6, seed = 2)
        val random = Random(3)
        val copy = ShortArray(piece) { (song[77_777 + it] + random.nextInt(-400, 400)).toShort() }
        assertEquals(77_777, SongMatch.find(copy, song, expected = 0))
    }

    @Test
    fun inALoopTheNearestPlaceIsTaken() {
        val bar = music(1, seed = 4)
        val loop = ShortArray(rate * 6) { bar[it % bar.size] }
        val at = SongMatch.find(loop.copyOfRange(10_000, 10_000 + piece), loop, expected = 10_000 + 3 * rate + 900)
        assertEquals(10_000 + 3 * rate, at)
    }

    /** [song] a quarter faster: every 40 ms a bit of 10 ms is left out, the first at [first]. */
    private fun faster(song: ShortArray, first: Int) =
        song.filterIndexed { i, _ -> i < first || (i - first) % (rate / 20) >= rate / 100 }.toShortArray()

    @Test
    fun aChangedTempoIsFoundThoughCutElsewhere() {
        val song = music(6, seed = 8)
        val one = faster(song, 0)
        val two = faster(song, 1_100)
        for (off in listOf(-14_000, 0, 9_000)) {
            val at = SongMatch.findStretched(two.copyOfRange(100_000, 100_000 + piece), one, 100_000 + off, rate)
            assertEquals("$off", 100_000.0, at!!.toDouble(), rate * 0.012)
        }
        assertNull(SongMatch.findStretched(music(1, seed = 9).copyOf(piece), one, 100_000, rate))
    }

    @Test
    fun nothingIsFoundInOtherMusicOrInSilence() {
        val song = music(6, seed = 5)
        assertNull(SongMatch.find(music(1, seed = 6).copyOf(piece), song, expected = 0))
        assertNull(SongMatch.find(ShortArray(piece), song, expected = 0))
        assertNull(SongMatch.find(song.copyOf(piece), ShortArray(song.size), expected = 0))
        assertNull(SongMatch.find(song, song.copyOf(piece), expected = 0))
    }
}
