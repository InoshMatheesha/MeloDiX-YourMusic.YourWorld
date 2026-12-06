package io.github.inoshmatheesha.melodix.core.sources.link

import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.OriginalFirst
import kotlin.math.abs

/** A song from another app (a Spotify playlist): only its name, artists and length are known. */
data class WantedSong(val title: String, val artists: List<String>, val durationMs: Long)

/**
 * Finds the same song on YouTube Music among search results.
 *
 * Only the original counts, never a cover, remix, live or sped-up version, and never
 * "the closest thing": a song with no good match is left out rather than swapped for
 * something else.
 *
 * A result matches when its title is the same song (ignoring "feat. ..." and
 * "- Remastered 2011" style endings) and it is by the same artist, or at least the
 * same length. A title that only contains the other one needs both.
 */
object SongMatch {

    /** Results this many ms longer or shorter are another recording. */
    private const val MAX_LENGTH_GAP = 20_000L

    /** Within this, the length alone says it is the same recording. */
    private const val SAME_LENGTH = 3_000L

    fun best(wanted: WantedSong, candidates: List<Track>): Track? {
        val wantedTitle = coreTitle(wanted.title)
        if (wantedTitle.isEmpty()) return null
        val wantedArtists = wanted.artists.map(::key).filter { it.length >= 2 }
        var best: Track? = null
        var bestScore = 0
        for (song in candidates) {
            if (OriginalFirst.isUnwantedVariant(song, wanted.title)) continue
            val gap = if (wanted.durationMs > 0 && song.durationMs > 0) abs(wanted.durationMs - song.durationMs) else null
            if (gap != null && gap > MAX_LENGTH_GAP) continue
            val songTitle = coreTitle(song.title)
            val sameTitle = songTitle == wantedTitle
            val nearTitle = !sameTitle && minOf(songTitle.length, wantedTitle.length) >= 4 &&
                (songTitle.contains(wantedTitle) || wantedTitle.contains(songTitle))
            val songArtists = key(song.artists.joinToString(" ") + " " + song.title)
            val sameArtist = wantedArtists.any { songArtists.contains(it) }
            val sameLength = gap != null && gap <= SAME_LENGTH
            val score = when {
                sameTitle && sameArtist && sameLength -> 5
                sameTitle && sameArtist -> 4
                sameTitle && sameLength -> 3
                nearTitle && sameArtist && (sameLength || gap == null) -> 2
                else -> 0
            }
            // Ties keep the earlier result: search order is usually right.
            if (score > bestScore) {
                best = song
                bestScore = score
            }
        }
        return best
    }

    /** What to search YouTube Music for. */
    fun query(wanted: WantedSong): String =
        (listOf(cleanTitle(wanted.title)) + wanted.artists.take(2)).joinToString(" ")

    /** The song's own name: no "(feat. X)", "- Remastered 2011", "[From "Film"]" and the like. */
    internal fun cleanTitle(title: String): String = title
        .replace(Regex("""\s*[(\[](?:feat\.?|ft\.?|with|from|remaster)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+-\s+(?:.*remaster.*|.*version.*|from .*|single.*|radio edit.*|mono|stereo)$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun coreTitle(title: String): String = key(cleanTitle(title))

    /** Lower case, letters and numbers only (vowel signs of scripts like Sinhala are kept). */
    private fun key(text: String): String = text.lowercase().replace(notWordChars, "")

    private val notWordChars = Regex("""[^\p{L}\p{M}\p{N}]+""")
}
