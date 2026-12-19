package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.sources.skip.NonMusicPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongOnlyRulesTest {

    // Despacito's music video, as marked on SponsorBlock: talking intro and outro.
    private val video = 281_521L
    private val despacito = listOf(NonMusicPart(0, 21_808, 282_000), NonMusicPart(249_380, 281_521, 281_521))

    @Test
    fun `a song without parts is unchanged`() {
        assertEquals(200_000L, SongOnlyRules.endMs(emptyList(), 200_000))
        assertEquals(0L, SongOnlyRules.startMs(emptyList(), 200_000))
        assertNull(SongOnlyRules.jumpFrom(0, emptyList(), 200_000))
    }

    @Test
    fun `talking intro is jumped over and the song ends where the music ends`() {
        assertEquals(21_808L, SongOnlyRules.startMs(despacito, video))
        assertEquals(21_808L, SongOnlyRules.jumpFrom(0, despacito, video))
        assertEquals(21_808L, SongOnlyRules.jumpFrom(10_000, despacito, video))
        assertEquals(249_380L, SongOnlyRules.endMs(despacito, video))
    }

    @Test
    fun `the music itself is never jumped`() {
        assertNull(SongOnlyRules.jumpFrom(21_808, despacito, video))
        assertNull(SongOnlyRules.jumpFrom(120_000, despacito, video))
        // Almost at the end of the intro: not worth a seek.
        assertNull(SongOnlyRules.jumpFrom(21_500, despacito, video))
    }

    @Test
    fun `talking at the end is never jumped, the song ends there instead`() {
        assertNull(SongOnlyRules.jumpFrom(250_000, despacito, video))
    }

    @Test
    fun `a part in the middle is jumped but does not end the song`() {
        val parts = listOf(NonMusicPart(100_000, 120_000))
        assertEquals(120_000L, SongOnlyRules.jumpFrom(105_000, parts, 240_000))
        assertEquals(240_000L, SongOnlyRules.endMs(parts, 240_000))
        assertEquals(0L, SongOnlyRules.startMs(parts, 240_000))
    }

    @Test
    fun `an end part that starts too early is not trusted`() {
        // Marks most of the video: the song would be cut, so nothing is skipped.
        val parts = listOf(NonMusicPart(20_000, 200_000))
        assertEquals(200_000L, SongOnlyRules.endMs(parts, 200_000))
        assertNull(SongOnlyRules.jumpFrom(25_000, parts, 200_000))
    }

    @Test
    fun `parts marked on a video of another length are not trusted`() {
        val parts = listOf(NonMusicPart(0, 20_000, 300_000), NonMusicPart(250_000, 300_000, 300_000))
        assertEquals(260_000L, SongOnlyRules.endMs(parts, 260_000))
        assertEquals(0L, SongOnlyRules.startMs(parts, 260_000))
        assertEquals(250_000L, SongOnlyRules.endMs(parts, 301_000))
    }

    @Test
    fun `the next song's start is known before its length`() {
        assertEquals(21_808L, SongOnlyRules.startMs(despacito, 0))
    }

    @Test
    fun `a part that does not start at the beginning is no intro`() {
        assertEquals(0L, SongOnlyRules.startMs(listOf(NonMusicPart(5_000, 20_000)), 200_000))
    }
}
