package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.Track

/**
 * Prefer the original song over covers, remixes, live versions, sped-up edits...
 * Same word list as the old Melodix (sidecar VARIANT_RE).
 */
object OriginalFirst {

    private val variantWords = Regex(
        """\b(cover|covered|karaoke|instrumental|nightcore|slowed|sped[\s-]?up|reverb|8d|remix|rmx|live|""" +
            """acoustic|tribute|mashup|mash[\s-]?up|medley|1[\s-]?hour|loop|bass[\s-]?boosted|lo-?fi|""" +
            """piano version|guitar version|unplugged|reprise|remake|parody)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The variant words in [text], lower-cased ("remix", "live", ...). */
    fun variantsIn(text: String): Set<String> =
        variantWords.findAll(text).map { it.value.lowercase() }.toSet()

    /**
     * True if [track] is a variant the user did not ask for: its title has a variant
     * word that the [query] does not have. Searching "song remix" still finds remixes.
     */
    fun isUnwantedVariant(track: Track, query: String = ""): Boolean {
        val asked = variantsIn(query)
        return variantsIn(track.title).any { it !in asked }
    }

    /**
     * Moves unwanted variants after the originals, keeping the source's order
     * otherwise (the source's own ranking is usually right).
     */
    fun rank(tracks: List<Track>, query: String): List<Track> {
        val (variants, originals) = tracks.partition { isUnwantedVariant(it, query) }
        return originals + variants
    }

    /** For autoplay: drops variants altogether (unless nothing else is left). */
    fun originalsOnly(tracks: List<Track>): List<Track> =
        tracks.filterNot { isUnwantedVariant(it) }.ifEmpty { tracks }
}
