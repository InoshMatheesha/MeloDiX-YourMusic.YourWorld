package io.github.inoshmatheesha.melodix.core.sources.home

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SriLankaTrendingTest {

    private val year = 2026

    private fun video(id: String, title: String, channel: String = "Some Channel", seconds: Long = 220, views: Long = 0) =
        VideoCandidate(id, title, channel, seconds, views)

    @Test
    fun keepsNewSinhalaSongs() {
        assertTrue(SriLankaTrending.isTrendingSong(video("1", "Mal Pipila (මල් පිපිලා) - Official Music Video"), year))
        assertTrue(SriLankaTrending.isTrendingSong(video("2", "Hithe Nam | New Sinhala Song 2026"), year))
    }

    @Test
    fun leavesOutWhatIsNotASingleNewSriLankanSong() {
        val out = listOf(
            video("a", "Sinhala Nonstop Collection 2026"),
            video("b", "Best Hindi songs | Sinhala remix"),
            video("c", "සිංහල සින්දු පැයක් - 2026"),
            video("d", "Old Sinhala song 2019 (Official Video)"),
            video("e", "Sinhala songs 2026"),
            video("f", "Sinhala song tutorial chords"),
            video("g", "පිපෙන මල", seconds = 40), // too short
            video("h", "පිපෙන මල", seconds = 900), // too long
            video("i", "English pop hit"), // nothing Sri Lankan about it
        )
        out.forEach { assertFalse(it.title, SriLankaTrending.isTrendingSong(it, year)) }
    }

    @Test
    fun picksMostViewedFirstWithoutRepeats() {
        val a = listOf(video("1", "පළමු ගීතය", views = 10), video("2", "දෙවන ගීතය", views = 500))
        val b = listOf(video("1", "පළමු ගීතය", views = 10), video("3", "පළමු ගීතය (Official Video)", views = 99))
        val picked = SriLankaTrending.pick(listOf(a, b), year)
        assertEquals(listOf("yt:2", "yt:1"), picked.map { it.id })
        assertEquals("https://i.ytimg.com/vi/2/hqdefault.jpg", picked[0].artworkUrl)
    }

    @Test
    fun cleansArtistDashSong() {
        val (title, artist) = SriLankaTrending.cleanTitle("Kasun Kalhara - සඳ එළිය (Official Music Video)", "Kasun Kalhara Official")
        assertEquals("සඳ එළිය", title)
        assertEquals("Kasun Kalhara", artist)
    }

    @Test
    fun cleansPipeTitlesAndTopicChannels() {
        val (title, artist) = SriLankaTrending.cleanTitle("Hithe Nam | Official Music Video | 2026", "Dilu Beats - Topic")
        assertEquals("Hithe Nam", title)
        assertEquals("Dilu Beats", artist)
    }

    private fun track(id: String, title: String, artist: String, seconds: Long) =
        Track(id = id, title = title, artists = listOf(artist), durationMs = seconds * 1000)

    @Test
    fun swapsTheVideoForItsSongVersion() {
        // The video has a 40 s intro; the song is just the music.
        val video = track("yt:video", "Mal Pipila (මල් පිපිලා)", "Kasun Kalhara", seconds = 260)
        val songs = listOf(
            track("yt:other", "Hithe Nam", "Dilu Beats", seconds = 210),
            track("yt:song", "Mal Pipila", "Kasun Kalhara", seconds = 220),
        )
        assertEquals("yt:song", SriLankaTrending.songVersion(video, songs)?.id)
    }

    @Test
    fun matchesTheSinhalaSpellingToo() {
        val video = track("yt:video", "Mal Pipila - මල් පිපිලා", "Someone", seconds = 240)
        val songs = listOf(track("yt:song", "මල් පිපිලා", "Kasun Kalhara", seconds = 230))
        assertEquals("yt:song", SriLankaTrending.songVersion(video, songs)?.id)
    }

    @Test
    fun prefersTheSameArtistWhenTitlesRepeat() {
        val video = track("yt:video", "Sanda", "Yohani", seconds = 230)
        val songs = listOf(
            track("yt:a", "Sanda", "Other Singer", seconds = 200),
            track("yt:b", "Sanda", "Yohani", seconds = 210),
        )
        assertEquals("yt:b", SriLankaTrending.songVersion(video, songs)?.id)
    }

    @Test
    fun longerTitleNeedsTheSameArtist() {
        val video = track("yt:video", "Adare Mal", "Sanuka", seconds = 230)
        val stranger = track("yt:a", "Adare Mal Wahi", "Someone Else", seconds = 200)
        assertNull(SriLankaTrending.songVersion(video, listOf(stranger)))
        val same = track("yt:b", "Adare Mal Wahi", "Sanuka", seconds = 200)
        assertEquals("yt:b", SriLankaTrending.songVersion(video, listOf(stranger, same))?.id)
    }

    @Test
    fun noSongVersionMeansNothing() {
        val video = track("yt:video", "Mal Pipila", "Kasun Kalhara", seconds = 240)
        val wrong = listOf(
            track("yt:remix", "Mal Pipila (Remix)", "Kasun Kalhara", seconds = 200), // a remix
            track("yt:slowed", "Mal Pipila - Slowed + Reverb", "Kasun Kalhara", seconds = 230), // an edit
            track("yt:long", "Mal Pipila", "Kasun Kalhara", seconds = 600), // another recording
            track("yt:clip", "Mal Pipila", "Kasun Kalhara", seconds = 30), // a snippet
            track("yt:else", "Hithe Nam", "Kasun Kalhara", seconds = 220), // another song
        )
        assertNull(SriLankaTrending.songVersion(video, wrong))
        assertNull(SriLankaTrending.songVersion(video, emptyList()))
    }
}
