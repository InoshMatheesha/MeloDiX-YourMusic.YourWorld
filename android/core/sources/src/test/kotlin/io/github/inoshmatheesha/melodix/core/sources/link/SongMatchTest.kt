package io.github.inoshmatheesha.melodix.core.sources.link

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongMatchTest {

    private fun song(id: String, title: String, artist: String, seconds: Long) =
        Track(id = id, title = title, artists = listOf(artist), durationMs = seconds * 1000)

    private val blinding = WantedSong("Blinding Lights", listOf("The Weeknd"), 200_040)

    @Test
    fun picksTheOriginalBySameTitleAndArtist() {
        val results = listOf(
            song("yt:cover", "Blinding Lights (Cover)", "Some Singer", 201),
            song("yt:remix", "Blinding Lights (Remix)", "The Weeknd", 210),
            song("yt:song", "Blinding Lights", "The Weeknd", 200),
        )
        assertEquals("yt:song", SongMatch.best(blinding, results)?.id)
    }

    @Test
    fun featAndRemasterEndingsAreIgnored() {
        val wanted = WantedSong("Under Pressure - Remastered 2011", listOf("Queen", "David Bowie"), 248_000)
        val results = listOf(song("yt:a", "Under Pressure", "Queen", 248))
        assertEquals("yt:a", SongMatch.best(wanted, results)?.id)

        val feat = WantedSong("Flower In A Hurricane (feat. Tame Impala, SZA) [From GTAVI: Original Score]", listOf("Justice"), 224_877)
        assertEquals("yt:b", SongMatch.best(feat, listOf(song("yt:b", "Flower In A Hurricane (feat. Tame Impala)", "Justice", 225)))?.id)
    }

    @Test
    fun sameTitleAndLengthIsEnoughWhenTheArtistIsSpelledDifferently() {
        val wanted = WantedSong("Sanda", listOf("යොහානි"), 230_000)
        assertEquals("yt:a", SongMatch.best(wanted, listOf(song("yt:a", "Sanda", "Yohani", 231)))?.id)
    }

    @Test
    fun neverTheClosestThing() {
        val wrong = listOf(
            song("yt:other", "Save Your Tears", "The Weeknd", 215), // another song
            song("yt:long", "Blinding Lights", "The Weeknd", 260), // another recording
            song("yt:stranger", "Blinding Lights", "A Stranger", 180), // same name, someone else
            song("yt:live", "Blinding Lights (Live)", "The Weeknd", 201),
        )
        assertNull(SongMatch.best(blinding, wrong))
    }

    @Test
    fun theSearchUsesTheCleanTitleAndArtists() {
        assertEquals("Under Pressure Queen David Bowie", SongMatch.query(WantedSong("Under Pressure - Remastered 2011", listOf("Queen", "David Bowie"), 0)))
    }
}
