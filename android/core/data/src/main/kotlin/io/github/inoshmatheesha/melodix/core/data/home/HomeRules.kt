package io.github.inoshmatheesha.melodix.core.data.home

import io.github.inoshmatheesha.melodix.core.data.history.PlayCount
import io.github.inoshmatheesha.melodix.core.model.Track
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/** An artist and how often their songs were played, with a cover to show until a photo is found. */
data class ArtistPlays(val name: String, val plays: Int, val cover: String?)

/** A planned Daily Mix: the artists it is about and some of their songs to start from. */
data class MixPlan(val artists: List<String>, val seeds: List<Track>)

/**
 * How the personal Home rows are worked out from the play history. Pure functions,
 * the same rules as the old app, so they are easy to test.
 */
object HomeRules {

    /** Quick picks next to the Liked songs tile (3 rows of 4 on the phone). */
    const val QUICK_PICKS = 11

    /** A row with fewer songs than this stays hidden, like the old app. */
    const val MIN_ROW = 3

    /** "Home": the latest different songs listened to. */
    fun quickPicks(recent: List<Track>, max: Int = QUICK_PICKS): List<Track> =
        recent.distinctBy { it.id }.distinctBy(::songKey).take(max)

    /** "On repeat": songs played at least twice, most played first. */
    fun onRepeat(counts: List<PlayCount>, max: Int = 20): List<Track> =
        counts.filter { it.plays >= 2 }
            .sortedWith(compareByDescending<PlayCount> { it.plays }.thenByDescending { it.lastPlayed })
            .map { it.track }
            .take(max)

    /** "Your top artists": artists by how many times their songs were played. */
    fun topArtists(counts: List<PlayCount>, max: Int = 12): List<ArtistPlays> {
        val byArtist = LinkedHashMap<String, ArtistPlays>()
        for (count in counts) {
            val name = count.track.artists.firstOrNull()?.trim().orEmpty()
            if (name.isEmpty() || name.equals("unknown artist", ignoreCase = true)) continue
            val key = name.lowercase()
            val known = byArtist[key]
            byArtist[key] = if (known == null) {
                ArtistPlays(name, count.plays, count.track.artworkUrl)
            } else {
                known.copy(plays = known.plays + count.plays, cover = known.cover ?: count.track.artworkUrl)
            }
        }
        return byArtist.values.sortedByDescending { it.plays }.take(max)
    }

    /**
     * The Daily Mixes for today, planned like the old app: the most played artists are
     * dealt round-robin into up to 5 mixes of at least 2 artists each, each starting
     * from a few of their most played songs. The [seed] (the day) keeps the plan the
     * same all day and changes it the next. Needs 4 artists or more.
     */
    fun planMixes(counts: List<PlayCount>, seed: Long): List<MixPlan> {
        val random = Random(seed)
        val byArtist = LinkedHashMap<String, MutableList<PlayCount>>()
        for (count in counts) {
            val name = count.track.artists.firstOrNull()?.trim().orEmpty()
            if (name.isEmpty()) continue
            byArtist.getOrPut(name.lowercase()) { mutableListOf() } += count
        }
        data class Weighted(val name: String, val tracks: List<Track>, val weight: Int)
        val artists = byArtist.values.map { plays ->
            val top = plays.shuffled(random).take(2)
            Weighted(plays.first().track.artists.first(), top.map { it.track }, top.sumOf { it.plays })
        }.sortedByDescending { it.weight }.take(28)
            // A little shuffle, weighted by plays, so the mixes are not the same every day.
            .map { it to it.weight * (0.65 + random.nextDouble() * 0.7) }
            .sortedByDescending { it.second }
            .map { it.first }
        if (artists.size < 4) return emptyList()

        val mixCount = minOf(5, artists.size / 2)
        val buckets = List(mixCount) { mutableListOf<Weighted>() }
        artists.forEachIndexed { rank, artist -> buckets[rank % mixCount] += artist }
        return buckets.filter { it.size >= 2 }.map { bucket ->
            MixPlan(artists = bucket.map { it.name }, seeds = bucket.flatMap { it.tracks }.take(6))
        }
    }

    /**
     * Several song radios merged into one list: they take turns, each song once (by id
     * or by the same title and artist), without the songs in [exclude].
     */
    fun mergeRadios(radios: List<List<Track>>, exclude: Set<String> = emptySet(), max: Int = 25): List<Track> {
        val ids = HashSet(exclude)
        val keys = HashSet<String>()
        val out = ArrayList<Track>()
        val longest = radios.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (radio in radios) {
                val track = radio.getOrNull(i) ?: continue
                if (track.id in ids || !keys.add(songKey(track))) continue
                ids += track.id
                out += track
                if (out.size == max) return out
            }
        }
        return out
    }

    /**
     * "Artists you might like": artists who show up in your radios and mixes but whom
     * you do not play yet, the most frequent first.
     */
    fun similarArtists(songs: List<Track>, known: Set<String>, max: Int = 12): List<String> {
        val knownKeys = known.mapTo(HashSet()) { it.lowercase() }
        return songs.mapNotNull { it.artists.firstOrNull()?.trim()?.takeIf(String::isNotEmpty) }
            .filter { it.lowercase() !in knownKeys }
            .groupingBy { it.lowercase() }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(max)
            .map { entry -> songs.first { it.artists.firstOrNull()?.trim()?.lowercase() == entry.key }.artists.first().trim() }
    }

    /** True while something saved at [savedAt] is younger than [maxAgeMs]. */
    fun isFresh(savedAt: Long, now: Long, maxAgeMs: Long): Boolean = now - savedAt in 0 until maxAgeMs

    /** "2026-12-06": the local day, for things that change once a day. */
    fun dayOf(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().toString()

    private fun songKey(track: Track) = track.title.trim().lowercase() + "|" + track.artistLine.trim().lowercase()
}
