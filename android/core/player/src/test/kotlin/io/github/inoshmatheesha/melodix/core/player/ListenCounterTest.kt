package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ListenCounterTest {

    private var now = 0L
    private val counter = ListenCounter { now }
    private val song = Track("yt:1", "Song", listOf("A"), durationMs = 200_000)

    @Test
    fun countsAfterThirtySecondsHeard() {
        counter.start(song, wallNowMs = 1_000, isPlaying = true)
        now = 29_000
        assertNull(counter.takeListen(200_000))
        assertEquals(1_000L, counter.msUntilCounts(200_000))
        now = 30_000
        val listen = counter.takeListen(200_000)!!
        assertEquals(song, listen.track)
        assertEquals(1_000L, listen.startedAtMs)
    }

    @Test
    fun pausedTimeDoesNotCount() {
        counter.start(song, 0, isPlaying = true)
        now = 20_000
        counter.setPlaying(false)
        now = 120_000 // paused for 100 s
        assertNull(counter.takeListen(200_000))
        counter.setPlaying(true)
        now = 130_000
        assertNotNull(counter.takeListen(200_000))
    }

    @Test
    fun countsOncePerPlay() {
        counter.start(song, 0, isPlaying = true)
        now = 40_000
        assertNotNull(counter.takeListen(200_000))
        now = 90_000
        assertNull(counter.takeListen(200_000))
        // Played again: counts again.
        counter.start(song, 90_000, isPlaying = true)
        now = 121_000
        assertNotNull(counter.takeListen(200_000))
    }

    @Test
    fun shortSongsCountAtHalf() {
        assertEquals(20_000L, ListenCounter.threshold(40_000))
        assertEquals(30_000L, ListenCounter.threshold(0))
        assertEquals(30_000L, ListenCounter.threshold(300_000))
    }

    @Test
    fun timeHeardIsHandedOutOnceInPieces() {
        counter.start(song, 0, isPlaying = true)
        now = 10_000
        assertEquals(10_000L, counter.takeHeard()!!.ms)
        // Nothing new yet.
        assertNull(counter.takeHeard())
        now = 14_000
        counter.setPlaying(false)
        now = 60_000
        // Paused time is not heard.
        assertEquals(4_000L, counter.takeHeard()!!.ms)
    }

    @Test
    fun aNewSongStartsItsOwnTime() {
        counter.start(song, 0, isPlaying = true)
        now = 5_000
        val other = Track("yt:2", "Other", listOf("B"))
        val last = counter.takeHeard()!!
        assertEquals(song, last.track)
        counter.start(other, 5_000, isPlaying = true)
        now = 8_000
        val heard = counter.takeHeard()!!
        assertEquals(other, heard.track)
        assertEquals(3_000L, heard.ms)
    }
}
