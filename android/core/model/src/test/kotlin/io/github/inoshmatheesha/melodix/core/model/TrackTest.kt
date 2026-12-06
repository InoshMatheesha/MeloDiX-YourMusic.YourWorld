package io.github.inoshmatheesha.melodix.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackTest {
    @Test
    fun artistLineJoinsAllArtists() {
        val track = Track(id = "yt:1", title = "Song", artists = listOf("A", "B"))
        assertEquals("A, B", track.artistLine)
    }

    @Test
    fun artistLineIsEmptyWithoutArtists() {
        assertEquals("", Track(id = "yt:1", title = "Song", artists = emptyList()).artistLine)
    }

    @Test
    fun sourceIdIsThePrefix() {
        assertEquals("yt", Track(id = "yt:abc", title = "S", artists = emptyList()).sourceId)
        assertEquals("sc", Track(id = "sc:soundcloud.com/a/b", title = "S", artists = emptyList()).sourceId)
    }

    @Test
    fun searchResultsEmptiness() {
        assertTrue(SearchResults().isEmpty)
        assertFalse(SearchResults(artists = listOf(Artist("yt:a", "A"))).isEmpty)
    }
}
