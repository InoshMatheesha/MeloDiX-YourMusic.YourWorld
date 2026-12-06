package io.github.inoshmatheesha.melodix.core.data.home

import io.github.inoshmatheesha.melodix.core.data.history.PlayCount
import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class HomeRulesTest {

    private fun song(id: String, artist: String = "A", title: String = "Song $id", cover: String? = "c$id") =
        Track(id = "yt:$id", title = title, artists = listOf(artist), artworkUrl = cover)

    private fun count(track: Track, plays: Int, last: Long = 0) = PlayCount(track, plays, last)

    @Test
    fun quickPicksAreTheLatestDifferentSongs() {
        val a = song("a")
        val b = song("b")
        // "a" again, and a re-upload of "b" with the same title and artist.
        val bAgain = song("b2", title = "Song b")
        val picks = HomeRules.quickPicks(listOf(a, b, a, bAgain, song("c")), max = 3)
        assertEquals(listOf("yt:a", "yt:b", "yt:c"), picks.map { it.id })
    }

    @Test
    fun onRepeatNeedsTwoPlaysAndPutsTheMostPlayedFirst() {
        val once = count(song("once"), 1)
        val twice = count(song("twice"), 2, last = 50)
        val often = count(song("often"), 9)
        val twiceLater = count(song("later"), 2, last = 90)
        val list = HomeRules.onRepeat(listOf(once, twice, often, twiceLater))
        assertEquals(listOf("yt:often", "yt:later", "yt:twice"), list.map { it.id })
    }

    @Test
    fun topArtistsAddUpPlaysAndSkipUnknownArtists() {
        val counts = listOf(
            count(song("1", "Bach", cover = null), 3),
            count(song("2", "Adele"), 4),
            count(song("3", "bach", cover = "cover3"), 2),
            count(song("4", "Unknown artist"), 50),
            count(song("5", ""), 50),
        )
        val top = HomeRules.topArtists(counts)
        assertEquals(listOf("Bach", "Adele"), top.map { it.name })
        assertEquals(5, top[0].plays)
        // The first cover found stands in for the photo.
        assertEquals("cover3", top[0].cover)
    }

    @Test
    fun mixesNeedFourArtists() {
        val counts = listOf("A", "B", "C").map { count(song(it, it), 3) }
        assertTrue(HomeRules.planMixes(counts, seed = 1).isEmpty())
    }

    @Test
    fun mixesShareTheArtistsAndStayTheSameAllDay() {
        val counts = (1..12).map { n -> count(song("s$n", "Artist $n"), 20 - n) }
        val plan = HomeRules.planMixes(counts, seed = 7)
        assertEquals(5, plan.size)
        assertTrue(plan.all { it.artists.size >= 2 })
        // Every artist is in exactly one mix.
        val all = plan.flatMap { it.artists }
        assertEquals(all.toSet().size, all.size)
        assertTrue(plan.all { it.seeds.isNotEmpty() })
        // Same day, same seed: the same mixes.
        assertEquals(plan, HomeRules.planMixes(counts, seed = 7))
    }

    @Test
    fun radiosTakeTurnsWithoutRepeatsOrExcludedSongs() {
        val r1 = listOf(song("a"), song("b"), song("c"))
        val r2 = listOf(song("x"), song("a"), song("b2", title = "Song b"), song("y"))
        val merged = HomeRules.mergeRadios(listOf(r1, r2), exclude = setOf("yt:c"))
        assertEquals(listOf("yt:a", "yt:x", "yt:b", "yt:y"), merged.map { it.id })
        assertEquals(2, HomeRules.mergeRadios(listOf(r1, r2), max = 2).size)
    }

    @Test
    fun similarArtistsAreNewOnesMostFrequentFirst() {
        val songs = listOf(
            song("1", "Known"), song("2", "New One"), song("3", "Other"),
            song("4", "new one"), song("5", "KNOWN"), song("6", "Other"), song("7", "new one"),
        )
        assertEquals(listOf("New One", "Other"), HomeRules.similarArtists(songs, known = setOf("known")))
    }

    @Test
    fun freshnessAndDays() {
        assertTrue(HomeRules.isFresh(savedAt = 1_000, now = 1_500, maxAgeMs = 1_000))
        assertFalse(HomeRules.isFresh(savedAt = 1_000, now = 2_000, maxAgeMs = 1_000))
        // Saved "in the future" (the clock moved back): fetch again.
        assertFalse(HomeRules.isFresh(savedAt = 5_000, now = 1_000, maxAgeMs = 10_000))
        assertEquals("1970-01-02", HomeRules.dayOf(86_400_000L + 5, ZoneOffset.UTC))
    }
}
