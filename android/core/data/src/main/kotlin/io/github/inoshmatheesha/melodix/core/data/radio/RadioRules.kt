package io.github.inoshmatheesha.melodix.core.data.radio

import io.github.inoshmatheesha.melodix.core.model.Track

/** Pure radio decisions (the desktop app's `station_batch`), kept apart so they are easy to test. */
object RadioRules {

    /** Songs played the moment a station is tuned (from the first seed radio to arrive); the rest follow. */
    const val FIRST = 8

    /** Songs added right after tuning in, and at each refill. */
    const val REFILL = 16

    /**
     * Which songs the next batch grows from (shuffled seeds go in):
     * - Familiar: 4 seeds.
     * - Balanced: 3 seeds and the last 2 songs played.
     * - Discover: the last 3 songs played and 1 seed.
     * Each song once; with no seeds at all, the songs played.
     */
    fun pickSeeds(mode: Int, seeds: List<Track>, recent: List<Track>): List<Track> {
        val back = { k: Int -> recent.asReversed().take(k) }
        val pick = when (mode) {
            Station.FAMILIAR -> seeds.take(4)
            Station.BALANCED -> seeds.take(3) + back(2)
            else -> back(3) + seeds.take(1)
        }.distinctBy(::songKey)
        return pick.ifEmpty { recent.distinctBy(::songKey) }
    }

    /**
     * The radios of several songs dealt out like cards, so no artist runs in a block.
     * Each song once (also another upload of the same title).
     */
    fun blend(piles: List<List<Track>>, n: Int): List<Track> {
        val out = ArrayList<Track>()
        val seen = HashSet<String>()
        val longest = piles.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (pile in piles) {
                val t = pile.getOrNull(i) ?: continue
                if (seen.add(coreTitle(t.title)) && seen.add(songKey(t))) out += t
                if (out.size >= n) return out
            }
        }
        return out
    }

    /**
     * The next songs of a station: the [blended] songs that are not queued, not by a
     * [muted] artist and (Discover) never [heard]. Familiar puts one of the listener's
     * [own] songs in every third place.
     */
    fun batch(
        mode: Int,
        blended: List<Track>,
        queued: List<Track>,
        muted: Collection<String>,
        heard: Set<String>,
        own: List<Track>,
        n: Int,
    ): List<Track> {
        val queuedKeys = queued.mapTo(HashSet(), ::songKey).apply { queued.mapTo(this) { it.id } }
        fun fresh(t: Track) = t.id !in queuedKeys && songKey(t) !in queuedKeys && !isMuted(t, muted)
        var list = blended.filter { fresh(it) && (mode != Station.DISCOVER || (it.id !in heard && songKey(it) !in heard)) }
        if (mode == Station.FAMILIAR) {
            val keys = list.mapTo(HashSet(), ::songKey)
            val mine = own.filter { fresh(it) && keys.add(songKey(it)) }.iterator()
            val out = ArrayList<Track>()
            list.forEachIndexed { i, t ->
                if (i % 3 == 2 && mine.hasNext()) out += mine.next()
                out += t
            }
            list = out
        }
        return list.take(n)
    }

    /** "More like this": [track] goes first in the seeds (at most [Station.MAX_SEEDS]) and its artist is welcome again. */
    fun moreLike(station: Station, track: Track): Station = station.copy(
        seeds = (listOf(track) + station.seeds.filterNot { songKey(it) == songKey(track) }).take(Station.MAX_SEEDS),
        muted = station.muted - artistKey(track),
    )

    /** "Not for this station": [track]'s artist is muted and leaves the seeds. */
    fun lessOf(station: Station, track: Track): Station {
        val artist = artistKey(track)
        return station.copy(
            muted = if (artist in station.muted) station.muted else station.muted + artist,
            seeds = station.seeds.filterNot { artistKey(it) == artist },
        )
    }

    fun isMuted(track: Track, muted: Collection<String>): Boolean =
        muted.isNotEmpty() && track.artists.any { it.trim().lowercase() in muted }

    fun artistKey(track: Track): String = track.artists.firstOrNull()?.trim()?.lowercase().orEmpty()

    /** The same song from another upload has the same key. */
    fun songKey(track: Track): String = coreTitle(track.title) + "|" + artistKey(track)

    /** The title without "(Official Video)", "[Lyrics]", "ft. …" and the like. */
    fun coreTitle(title: String): String = title.lowercase()
        .replace(BRACKETS, " ")
        .substringBefore(" ft.").substringBefore(" feat.")
        .replace(SPACES, " ")
        .trim()

    private val BRACKETS = Regex("""[(\[][^)\]]*[)\]]""")
    private val SPACES = Regex("""\s+""")
}
