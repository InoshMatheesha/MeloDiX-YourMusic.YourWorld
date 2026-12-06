package io.github.inoshmatheesha.melodix.core.data.library

import io.github.inoshmatheesha.melodix.core.data.db.PlaylistCover
import io.github.inoshmatheesha.melodix.core.data.history.PlayCount
import io.github.inoshmatheesha.melodix.core.model.Track
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A listen in the History page: the song and when it started. */
data class HistoryEntry(val track: Track, val playedAt: Long)

/** One day of History: [day] and its listens, the latest first. */
data class HistoryDay(val day: LocalDate, val entries: List<HistoryEntry>)

/**
 * An artist in "Your artists": how many of their songs you liked and how often you
 * played them, and those songs (liked first, then the most played).
 */
data class ArtistStat(val name: String, val liked: Int, val plays: Int, val tracks: List<Track>)

/** The library's small rules, kept apart from the database so they are easy to test. */
object LibraryRules {

    /** Longest playlist name. */
    const val MAX_NAME = 60

    /** How many covers a playlist collage shows. */
    const val COLLAGE = 4

    /** A playlist name as typed, tidied: trimmed, single spaces, at most [MAX_NAME]. Blank = null. */
    fun cleanName(name: String): String? =
        name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).trim().takeIf { it.isNotEmpty() }

    /** "My playlist", or "My playlist 2", 3, ... when that name is taken. */
    fun freeName(base: String, taken: Collection<String>): String {
        val names = taken.map { it.lowercase() }.toHashSet()
        if (base.lowercase() !in names) return base
        var n = 2
        while ("$base $n".lowercase() in names) n++
        return "$base $n"
    }

    /** Up to [COLLAGE] different covers per playlist, in playlist order. */
    fun playlistCovers(covers: List<PlaylistCover>): Map<Long, List<String>> {
        val out = LinkedHashMap<Long, MutableList<String>>()
        for (cover in covers) {
            val list = out.getOrPut(cover.playlistId) { ArrayList(COLLAGE) }
            if (list.size < COLLAGE && cover.artworkUrl !in list) list += cover.artworkUrl
        }
        return out
    }

    /** History split into days (local time), the latest day first. */
    fun historyDays(entries: List<HistoryEntry>, zone: ZoneId): List<HistoryDay> =
        entries
            .sortedByDescending { it.playedAt }
            .groupBy { Instant.ofEpochMilli(it.playedAt).atZone(zone).toLocalDate() }
            .map { (day, list) -> HistoryDay(day, list) }

    /**
     * Your artists, from what you liked and played. A like counts as much as three
     * plays. Each artist of a song with several artists gets the credit.
     */
    fun yourArtists(liked: List<Track>, played: List<PlayCount>, limit: Int = 50): List<ArtistStat> {
        class Tally(val name: String) {
            var liked = 0
            var plays = 0
            val likedTracks = LinkedHashMap<String, Track>()
            val playedTracks = LinkedHashMap<String, Pair<Track, Int>>()
        }
        val byKey = LinkedHashMap<String, Tally>()
        fun tally(name: String) = byKey.getOrPut(name.trim().lowercase()) { Tally(name.trim()) }

        for (track in liked) {
            for (artist in track.artists.filter { it.isNotBlank() }) {
                tally(artist).apply {
                    this.liked++
                    likedTracks.putIfAbsent(track.id, track)
                }
            }
        }
        for (count in played) {
            for (artist in count.track.artists.filter { it.isNotBlank() }) {
                tally(artist).apply {
                    plays += count.plays
                    playedTracks.putIfAbsent(count.track.id, count.track to count.plays)
                }
            }
        }
        return byKey.values
            .sortedWith(compareByDescending<Tally> { it.liked * 3 + it.plays }.thenBy { it.name.lowercase() })
            .take(limit)
            .map { t ->
                val mostPlayed = t.playedTracks.values.sortedByDescending { it.second }.map { it.first }
                val tracks = (t.likedTracks.values + mostPlayed).distinctBy { it.id }
                ArtistStat(t.name, t.liked, t.plays, tracks)
            }
    }
}
