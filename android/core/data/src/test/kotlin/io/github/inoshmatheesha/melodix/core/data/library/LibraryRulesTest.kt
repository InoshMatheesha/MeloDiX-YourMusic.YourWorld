package io.github.inoshmatheesha.melodix.core.data.library

import io.github.inoshmatheesha.melodix.core.data.db.PlaylistCover
import io.github.inoshmatheesha.melodix.core.data.history.PlayCount
import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class LibraryRulesTest {

    private fun song(id: String, vararg artists: String) = Track("yt:$id", "Song $id", artists.toList())

    @Test
    fun namesAreTidied() {
        assertEquals("Road trip", LibraryRules.cleanName("  Road    trip "))
        assertNull(LibraryRules.cleanName("   "))
        assertEquals(LibraryRules.MAX_NAME, LibraryRules.cleanName("x".repeat(100))!!.length)
    }

    @Test
    fun freeNameCountsUpPastTakenNames() {
        assertEquals("My playlist", LibraryRules.freeName("My playlist", listOf("Gym")))
        assertEquals("My playlist 2", LibraryRules.freeName("My playlist", listOf("my playlist")))
        assertEquals("My playlist 3", LibraryRules.freeName("My playlist", listOf("My playlist", "My playlist 2")))
    }

    @Test
    fun collageTakesFourDifferentCoversPerPlaylist() {
        val covers = listOf(
            PlaylistCover(1, "a"), PlaylistCover(1, "a"), PlaylistCover(1, "b"), PlaylistCover(1, "c"),
            PlaylistCover(1, "d"), PlaylistCover(1, "e"), PlaylistCover(2, "z"),
        )
        val collage = LibraryRules.playlistCovers(covers)
        assertEquals(listOf("a", "b", "c", "d"), collage[1])
        assertEquals(listOf("z"), collage[2])
    }

    @Test
    fun historyIsSplitIntoDaysLatestFirst() {
        fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val entries = listOf(
            HistoryEntry(song("a"), at(4, 9)),
            HistoryEntry(song("b"), at(5, 23)),
            HistoryEntry(song("c"), at(5, 1)),
        )
        val days = LibraryRules.historyDays(entries, ZoneOffset.UTC)
        assertEquals(listOf(LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 4)), days.map { it.day })
        assertEquals(listOf("yt:b", "yt:c"), days[0].entries.map { it.track.id })
    }

    @Test
    fun aLikeCountsAsThreePlays() {
        val liked = listOf(song("1", "Liked Artist"))
        val played = listOf(PlayCount(song("2", "Played Artist"), plays = 2, lastPlayed = 0))
        val artists = LibraryRules.yourArtists(liked, played)
        assertEquals(listOf("Liked Artist", "Played Artist"), artists.map { it.name })
    }

    @Test
    fun everyArtistOfASongGetsCreditAndNamesMergeIgnoringCase() {
        val liked = listOf(song("1", "A", "B"))
        val played = listOf(PlayCount(song("2", "a"), plays = 4, lastPlayed = 0))
        val artists = LibraryRules.yourArtists(liked, played)
        val a = artists.first { it.name == "A" }
        assertEquals(1, a.liked)
        assertEquals(4, a.plays)
        // Liked songs first, then the most played.
        assertEquals(listOf("yt:1", "yt:2"), a.tracks.map { it.id })
        assertEquals(1, artists.first { it.name == "B" }.liked)
    }
}
