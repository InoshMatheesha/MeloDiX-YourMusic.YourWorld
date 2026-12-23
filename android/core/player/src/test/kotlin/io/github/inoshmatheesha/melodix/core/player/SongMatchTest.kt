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

    @Test
    fun nothingIsFoundInOtherMusicOrInSilence() {
        val song = music(6, seed = 5)
        assertNull(SongMatch.find(music(1, seed = 6).copyOf(piece), song, expected = 0))
        assertNull(SongMatch.find(ShortArray(piece), song, expected = 0))
        assertNull(SongMatch.find(song.copyOf(piece), ShortArray(song.size), expected = 0))
        assertNull(SongMatch.find(song, song.copyOf(piece), expected = 0))
    }
}
