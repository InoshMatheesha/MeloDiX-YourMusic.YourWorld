package io.github.inoshmatheesha.melodix.core.data.wrapped

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class WrappedStatsTest {

    private fun song(id: String, vararg artists: String) = Track("yt:$id", "Song $id", artists.toList(), artworkUrl = "art$id")
    private fun stat(id: String, plays: Int, minutes: Long, vararg artists: String) = TrackStat(song(id, *artists), plays, minutes * 60_000)

    @Test
    fun periodsEndTodayAndStartWhereTheyShould() {
        val today = LocalDate.of(2026, 12, 6)
        val day = today.toEpochDay().toInt()
        assertEquals(day..day, WrappedStats.days(WrappedPeriod.Today, today))
        assertEquals(LocalDate.of(2026, 12, 1).toEpochDay().toInt()..day, WrappedStats.days(WrappedPeriod.Month, today))
        assertEquals(LocalDate.of(2026, 1, 1).toEpochDay().toInt()..day, WrappedStats.days(WrappedPeriod.Year, today))
        assertEquals(Int.MIN_VALUE, WrappedStats.days(WrappedPeriod.AllTime, today).first)
    }

    @Test
    fun theDayIsTheLocalDate() {
        val lateNight = LocalDateTime.of(2026, 12, 5, 23, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(LocalDate.of(2026, 12, 5).toEpochDay().toInt(), WrappedStats.dayOf(lateNight, ZoneOffset.UTC))
        // In Sri Lanka (UTC+5:30) that moment is already the next day.
        assertEquals(LocalDate.of(2026, 12, 6).toEpochDay().toInt(), WrappedStats.dayOf(lateNight, ZoneOffset.ofHoursMinutes(5, 30)))
    }

    @Test
    fun totalsCountPlaysAndAllTimeHeard() {
        val summary = WrappedStats.summarize(
            listOf(stat("a", 3, 10, "X"), stat("b", 1, 3, "Y"), stat("skipped", 0, 1, "Z")),
        )
        assertEquals(4, summary.plays)
        assertEquals(14 * 60_000L, summary.listenedMs)
        // A song never played long enough is time, not a "track played".
        assertEquals(2, summary.uniqueTracks)
        assertEquals(2, summary.uniqueArtists)
        assertEquals(listOf("yt:a", "yt:b"), summary.topTracks.map { it.track.id })
    }

    @Test
    fun ties_areBrokenByTimeHeard() {
        val summary = WrappedStats.summarize(listOf(stat("short", 2, 2, "A"), stat("long", 2, 9, "B")))
        assertEquals(listOf("yt:long", "yt:short"), summary.topTracks.map { it.track.id })
        assertEquals(listOf("B", "A"), summary.topArtists.map { it.name })
    }

    @Test
    fun everyArtistOfASongGetsCreditAndNamesMergeIgnoringCase() {
        val summary = WrappedStats.summarize(listOf(stat("1", 2, 6, "Daft Punk", "The Weeknd"), stat("2", 3, 9, "the weeknd")))
        val weeknd = summary.topArtists.first()
        assertEquals("The Weeknd", weeknd.name)
        assertEquals(5, weeknd.plays)
        assertEquals(15 * 60_000L, weeknd.listenedMs)
        // Their cover is the one of their most played song.
        assertEquals("art2", weeknd.artworkUrl)
        assertEquals(listOf("yt:2", "yt:1"), weeknd.tracks.map { it.id })
        assertEquals(2, summary.uniqueArtists)
    }

    @Test
    fun listsStopAtTheTop() {
        val many = (1..30).map { stat("$it", it, 1, "Artist $it") }
        val summary = WrappedStats.summarize(many, top = 10)
        assertEquals(10, summary.topTracks.size)
        assertEquals("yt:30", summary.topTracks.first().track.id)
        assertEquals(10, summary.topArtists.size)
        assertEquals(30, summary.uniqueArtists)
    }

    @Test
    fun emptyAndNearlyEmpty() {
        assertTrue(WrappedStats.summarize(emptyList()).isEmpty)
        assertTrue(WrappedSummary.Empty.isEmpty)
    }

    @Test
    fun listeningTimeReadsLikeTheOldApp() {
        assertEquals("45s", WrappedStats.formatListening(45_000))
        assertEquals("12m", WrappedStats.formatListening(12 * 60_000 + 30_000))
        assertEquals("3h 12m", WrappedStats.formatListening((3 * 60 + 12) * 60_000L))
        assertEquals("0s", WrappedStats.formatListening(-5))
    }
}
