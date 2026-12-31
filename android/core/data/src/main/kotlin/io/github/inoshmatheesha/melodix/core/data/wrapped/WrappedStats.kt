package io.github.inoshmatheesha.melodix.core.data.wrapped

import io.github.inoshmatheesha.melodix.core.model.Track
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The Wrapped tabs. */
enum class WrappedPeriod { Today, Month, Year, AllTime }

/** A song in Wrapped: plays and time heard in the period. */
data class TrackStat(val track: Track, val plays: Int, val listenedMs: Long)

/** An artist in Wrapped. [artworkUrl] is the cover of their most played song. */
data class ArtistTotal(
    val name: String,
    val plays: Int,
    val listenedMs: Long,
    val artworkUrl: String?,
    val tracks: List<Track>,
)

/** Everything the Wrapped page shows for one period. */
data class WrappedSummary(
    val plays: Int,
    val listenedMs: Long,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val topTracks: List<TrackStat>,
    val topArtists: List<ArtistTotal>,
) {
    val isEmpty: Boolean get() = plays == 0 && listenedMs < 1_000

    companion object {
        val Empty = WrappedSummary(0, 0, 0, 0, emptyList(), emptyList())
    }
}

/** Wrapped's sums, kept apart from the database so they are easy to test. */
object WrappedStats {

    const val TOP = 10

    /** The day number Wrapped files [wallMs] under: the local date, as days since 1970-01-01. */
    fun dayOf(wallMs: Long, zone: ZoneId): Int = Instant.ofEpochMilli(wallMs).atZone(zone).toLocalDate().toEpochDay().toInt()

    /** The days a tab covers, up to [today]. */
    fun days(period: WrappedPeriod, today: LocalDate): IntRange {
        val end = today.toEpochDay().toInt()
        val start = when (period) {
            WrappedPeriod.Today -> end
            WrappedPeriod.Month -> today.withDayOfMonth(1).toEpochDay().toInt()
            WrappedPeriod.Year -> today.withDayOfYear(1).toEpochDay().toInt()
            WrappedPeriod.AllTime -> Int.MIN_VALUE
        }
        return start..end
    }

    /**
     * This phone's songs and your other devices' as one list. The same song is one row, also
     * when the devices play it from different links (then its title and artist say so).
     */
    fun together(own: List<TrackStat>, others: List<TrackStat>): List<TrackStat> {
        if (others.isEmpty()) return own
        fun name(track: Track) = track.title.trim().lowercase() + "|" + track.artistLine.trim().lowercase()
        val rows = own.toMutableList()
        val byId = HashMap<String, Int>()
        val byName = HashMap<String, Int>()
        rows.forEachIndexed { i, row -> byId[row.track.id] = i; byName.putIfAbsent(name(row.track), i) }
        for (other in others) {
            val at = byId[other.track.id] ?: byName[name(other.track)]
            if (at == null) {
                byId[other.track.id] = rows.size
                byName[name(other.track)] = rows.size
                rows += other
            } else {
                rows[at] = rows[at].let { it.copy(plays = it.plays + other.plays, listenedMs = it.listenedMs + other.listenedMs) }
            }
        }
        return rows
    }

    /**
     * The totals, top songs and top artists of [songs]. A song only heard for a moment
     * (never long enough to count as a play) adds to the time, but not to the lists.
     * Every artist of a song with several artists gets its plays and time.
     */
    fun summarize(songs: List<TrackStat>, top: Int = TOP): WrappedSummary {
        val played = songs.filter { it.plays > 0 }
        val topTracks = played.sortedWith(
            compareByDescending<TrackStat> { it.plays }.thenByDescending { it.listenedMs }.thenBy { it.track.title.lowercase() },
        )

        class Tally(var name: String) {
            var plays = 0
            var listenedMs = 0L
            val heard = ArrayList<TrackStat>()
        }
        val artists = LinkedHashMap<String, Tally>()
        for (stat in topTracks) {
            for (name in stat.track.artists.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) {
                artists.getOrPut(name.lowercase()) { Tally(name) }.apply {
                    // Spelled differently on different songs: keep the properly capitalised one.
                    if (name.count { it.isUpperCase() } > this.name.count { it.isUpperCase() }) this.name = name
                    plays += stat.plays
                    listenedMs += stat.listenedMs
                    heard += stat
                }
            }
        }
        val topArtists = artists.values
            .sortedWith(compareByDescending<Tally> { it.plays }.thenByDescending { it.listenedMs }.thenBy { it.name.lowercase() })
            .take(top)
            .map { tally ->
                ArtistTotal(
                    name = tally.name,
                    plays = tally.plays,
                    listenedMs = tally.listenedMs,
                    artworkUrl = tally.heard.firstNotNullOfOrNull { it.track.artworkUrl },
                    tracks = tally.heard.map { it.track },
                )
            }
        return WrappedSummary(
            plays = played.sumOf { it.plays },
            listenedMs = songs.sumOf { it.listenedMs },
            uniqueTracks = played.size,
            uniqueArtists = artists.size,
            topTracks = topTracks.take(top),
            topArtists = topArtists,
        )
    }

    /** "3h 12m", "12m", "45s": time listened, the old Melodix way. */
    fun formatListening(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return when {
            hours >= 1 -> "${hours}h ${minutes}m"
            minutes >= 1 -> "${minutes}m"
            else -> "${seconds}s"
        }
    }
}
